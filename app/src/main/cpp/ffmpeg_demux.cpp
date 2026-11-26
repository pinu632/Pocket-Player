#include <jni.h>
#include <android/log.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>
#include <cstdint>
#include <climits>
#include <cstring>
#include <cstdio>
#include <memory>
#include <string>
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/bsf.h>
#include <libavcodec/codec_desc.h>
#include <libavutil/mathematics.h>
}

namespace {
struct Source {
    int fd = -1;
    int64_t start = 0, length = -1, position = 0;
};
struct Demux {
    Source source;
    AVFormatContext* format = nullptr;
    AVIOContext* io = nullptr;
    AVPacket* packet = nullptr;
    AVBSFContext* filter = nullptr;
    int selected = -1;
    bool cached = false, inputEof = false, filterFlushed = false;
    ~Demux() {
        av_bsf_free(&filter);
        av_packet_free(&packet);
        avformat_close_input(&format);
        if (io) { av_freep(&io->buffer); avio_context_free(&io); }
        if (source.fd >= 0) close(source.fd);
    }
};
void fail(JNIEnv* env, const char* operation, int code = 0) {
    char detail[AV_ERROR_MAX_STRING_SIZE] = {};
    if (code < 0) av_strerror(code, detail, sizeof(detail));
    char message[512];
    snprintf(message, sizeof(message), "%s%s%s", operation, code < 0 ? ": " : "", detail);
    env->ThrowNew(env->FindClass("java/io/IOException"), message);
}
int readBytes(void* opaque, uint8_t* buffer, int size) {
    auto* source = static_cast<Source*>(opaque);
    if (source->length >= 0) {
        int64_t remaining = source->length - source->position;
        if (remaining <= 0) return AVERROR_EOF;
        if (remaining < size) size = static_cast<int>(remaining);
    }
    ssize_t result;
    do { result = pread(source->fd, buffer, size, source->start + source->position); }
    while (result < 0 && errno == EINTR);
    if (result < 0) return AVERROR(errno);
    if (result == 0) return AVERROR_EOF;
    source->position += result;
    return static_cast<int>(result);
}
int64_t seekBytes(void* opaque, int64_t offset, int whence) {
    auto* source = static_cast<Source*>(opaque);
    if (whence & AVSEEK_SIZE) return source->length >= 0 ? source->length : AVERROR(ENOSYS);
    whence &= ~AVSEEK_FORCE;
    int64_t base = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? source->position
            : whence == SEEK_END && source->length >= 0 ? source->length : -1;
    if (base < 0 || (offset > 0 && base > INT64_MAX - offset)) return AVERROR(EINVAL);
    int64_t next = base + offset;
    if (next < 0) return AVERROR(EINVAL);
    source->position = next;
    return next;
}
const char* mimeFor(AVCodecID codec) {
    switch (codec) {
        case AV_CODEC_ID_H264: return "video/avc";
        case AV_CODEC_ID_HEVC: return "video/hevc";
        case AV_CODEC_ID_MPEG4: return "video/mp4v-es";
        case AV_CODEC_ID_MPEG2VIDEO: return "video/mpeg2";
        case AV_CODEC_ID_VP8: return "video/x-vnd.on2.vp8";
        case AV_CODEC_ID_VP9: return "video/x-vnd.on2.vp9";
        case AV_CODEC_ID_AV1: return "video/av01";
        case AV_CODEC_ID_AAC: return "audio/mp4a-latm";
        case AV_CODEC_ID_MP3: return "audio/mpeg";
        case AV_CODEC_ID_MP2: return "audio/mpeg-L2";
        case AV_CODEC_ID_OPUS: return "audio/opus";
        case AV_CODEC_ID_VORBIS: return "audio/vorbis";
        case AV_CODEC_ID_FLAC: return "audio/flac";
        case AV_CODEC_ID_PCM_S16LE:
        case AV_CODEC_ID_PCM_S24LE:
        case AV_CODEC_ID_PCM_S32LE:
        case AV_CODEC_ID_PCM_F32LE: return "audio/raw";
        case AV_CODEC_ID_ALAC: return "audio/alac";
        case AV_CODEC_ID_DTS: return "audio/vnd.dts";
        case AV_CODEC_ID_TRUEHD: return "audio/true-hd";
        case AV_CODEC_ID_AC3: return "audio/ac3";
        case AV_CODEC_ID_EAC3: return "audio/eac3";
        default: return "";
    }
}
int ensurePacket(Demux* demux) {
    if (demux->cached) return 0;
    if (demux->selected < 0) return AVERROR_EOF;
    while (true) {
        if (demux->filter) {
            int result = av_bsf_receive_packet(demux->filter, demux->packet);
            if (result == 0) { demux->cached = true; return 0; }
            if (result != AVERROR(EAGAIN)) return result;
        }
        if (demux->inputEof) return AVERROR_EOF;
        int result = av_read_frame(demux->format, demux->packet);
        if (result == AVERROR_EOF) {
            demux->inputEof = true;
            if (demux->filter && !demux->filterFlushed) {
                demux->filterFlushed = true;
                result = av_bsf_send_packet(demux->filter, nullptr);
                if (result < 0) return result;
                continue;
            }
            return AVERROR_EOF;
        }
        if (result < 0) return result;
        if (demux->packet->stream_index != demux->selected) {
            av_packet_unref(demux->packet);
            continue;
        }
        if (!demux->filter) { demux->cached = true; return 0; }
        result = av_bsf_send_packet(demux->filter, demux->packet);
        if (result < 0) return result;
    }
}
const char* subtitleMime(AVCodecID codec) {
    switch (codec) {
        case AV_CODEC_ID_SUBRIP: return "application/x-subrip";
        case AV_CODEC_ID_ASS:
        case AV_CODEC_ID_SSA: return "text/x-ssa";
        case AV_CODEC_ID_WEBVTT: return "text/vtt";
        case AV_CODEC_ID_MOV_TEXT: return "application/x-quicktime-tx3g";
        case AV_CODEC_ID_TEXT: return "text/plain";
        case AV_CODEC_ID_HDMV_PGS_SUBTITLE: return "application/pgs";
        case AV_CODEC_ID_DVD_SUBTITLE: return "application/vobsub";
        case AV_CODEC_ID_DVB_SUBTITLE: return "application/dvbsubs";
        default: return "application/octet-stream"; // Unknown codecs must still appear in the list.
    }
}
jstring utf8String(JNIEnv* env, const char* text) {
    if (!text) text = "";
    // Container metadata is standard UTF-8, not JNI modified UTF-8.
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(strlen(text)));
    if (!bytes) return nullptr;
    env->SetByteArrayRegion(bytes, 0, env->GetArrayLength(bytes),
            reinterpret_cast<const jbyte*>(text));
    jclass stringClass = env->FindClass("java/lang/String");
    jmethodID constructor = stringClass
            ? env->GetMethodID(stringClass, "<init>", "([BLjava/lang/String;)V") : nullptr;
    jstring charset = env->NewStringUTF("UTF-8");
    jstring result = constructor && charset ? static_cast<jstring>(
            env->NewObject(stringClass, constructor, bytes, charset)) : nullptr;
    env->DeleteLocalRef(bytes);
    if (charset) env->DeleteLocalRef(charset);
    if (stringClass) env->DeleteLocalRef(stringClass);
    return result;
}
Demux* from(jlong handle) { return reinterpret_cast<Demux*>(handle); }
}
#define JNI_METHOD(name) Java_com_pinu_pocketplayer_media_FfmpegMediaExtractor_##name

extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(nativeOpen)(
        JNIEnv* env, jclass, jint fd, jlong offset, jlong length) {
    auto demux = std::make_unique<Demux>();
    demux->source.fd = dup(fd);
    if (demux->source.fd < 0) { fail(env, "dup", AVERROR(errno)); return 0; }
    demux->source.start = offset;
    demux->source.length = length;
    struct stat info{};
    if (length < 0 && fstat(demux->source.fd, &info) == 0 && S_ISREG(info.st_mode)) {
        demux->source.length = info.st_size - offset;
    }
    if (lseek(demux->source.fd, 0, SEEK_CUR) < 0) {
        fail(env, "Video provider must expose a seekable descriptor"); return 0;
    }
    auto* buffer = static_cast<uint8_t*>(av_malloc(64 * 1024));
    if (!buffer) { fail(env, "AVIO buffer allocation"); return 0; }
    demux->io = avio_alloc_context(buffer, 64 * 1024, 0, &demux->source, readBytes, nullptr, seekBytes);
    if (!demux->io) { av_free(buffer); fail(env, "AVIO allocation"); return 0; }
    demux->format = avformat_alloc_context();
    if (!demux->format) { fail(env, "Format allocation"); return 0; }
    demux->format->pb = demux->io;
    demux->format->flags |= AVFMT_FLAG_CUSTOM_IO;
    int result = avformat_open_input(&demux->format, nullptr, nullptr, nullptr);
    if (result < 0) { fail(env, "Open container", result); return 0; }
    result = avformat_find_stream_info(demux->format, nullptr);
    if (result < 0) { fail(env, "Read stream information", result); return 0; }
    __android_log_print(ANDROID_LOG_INFO, "FFmpegDemux", "container=%s streams=%u",
            demux->format->iformat->name, demux->format->nb_streams);
    demux->packet = av_packet_alloc();
    if (!demux->packet) { fail(env, "Packet allocation"); return 0; }
    return reinterpret_cast<jlong>(demux.release());
}

extern "C" JNIEXPORT jint JNICALL JNI_METHOD(nativeFindTrack)(
        JNIEnv* env, jclass, jlong handle, jstring mime, jint ordinal) {
    if (!mime) return -1;
    auto* demux = from(handle);
    const char* wanted = env->GetStringUTFChars(mime, nullptr);
    if (!wanted) return -1;
    int found = -1;
    for (unsigned i = 0; i < demux->format->nb_streams; ++i) {
        const char* candidate = mimeFor(demux->format->streams[i]->codecpar->codec_id);
        bool match = strcmp(wanted, candidate) == 0
                || (strcmp(wanted, "video/dolby-vision") == 0 && strcmp(candidate, "video/hevc") == 0);
        if (match && ordinal-- == 0) { found = static_cast<int>(i); break; }
    }
    env->ReleaseStringUTFChars(mime, wanted);
    return found;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nativeSelect)(
        JNIEnv* env, jclass, jlong handle, jint index) {
    auto* demux = from(handle);
    if (index < -1 || index >= static_cast<int>(demux->format->nb_streams)) {
        fail(env, "Invalid track index"); return;
    }
    demux->selected = index;
    demux->cached = false;
    demux->inputEof = demux->filterFlushed = false;
    av_packet_unref(demux->packet);
    av_bsf_free(&demux->filter);
    if (index < 0) return;
    AVStream* stream = demux->format->streams[index];
    const char* filter = stream->codecpar->codec_id == AV_CODEC_ID_H264 ? "h264_mp4toannexb"
            : stream->codecpar->codec_id == AV_CODEC_ID_HEVC ? "hevc_mp4toannexb" : nullptr;
    if (filter) {
        int result = av_bsf_alloc(av_bsf_get_by_name(filter), &demux->filter);
        if (result >= 0) result = avcodec_parameters_copy(demux->filter->par_in, stream->codecpar);
        if (result >= 0) {
            demux->filter->time_base_in = stream->time_base;
            result = av_bsf_init(demux->filter);
        }
        if (result < 0) fail(env, "Initialize packet conversion", result);
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL JNI_METHOD(nativeGetSubtitleTracks)(
        JNIEnv* env, jclass, jlong handle) {
    auto* demux = from(handle);
    jclass type = env->FindClass("com/pinu/pocketplayer/model/SubtitleTrackInfo");
    if (!type) return nullptr;
    jmethodID constructor = env->GetMethodID(type, "<init>",
            "(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZZZ[B)V");
    if (!constructor) { env->DeleteLocalRef(type); return nullptr; }
    int count = 0;
    for (unsigned i = 0; i < demux->format->nb_streams; i++) {
        if (demux->format->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_SUBTITLE) count++;
    }
    jobjectArray result = env->NewObjectArray(count, type, nullptr);
    if (!result) { env->DeleteLocalRef(type); return nullptr; }
    int row = 0;
    for (unsigned i = 0; i < demux->format->nb_streams; i++) {
        AVStream* stream = demux->format->streams[i];
        AVCodecParameters* parameters = stream->codecpar;
        if (parameters->codec_type != AVMEDIA_TYPE_SUBTITLE) continue;
        AVDictionaryEntry* title = av_dict_get(stream->metadata, "title", nullptr, 0);
        AVDictionaryEntry* language = av_dict_get(stream->metadata, "language", nullptr, 0);
        std::string fallback = "Subtitle " + std::to_string(row + 1);
        jstring strings[] = {
            utf8String(env, avcodec_get_name(parameters->codec_id)),
            utf8String(env, subtitleMime(parameters->codec_id)),
            utf8String(env, title && title->value[0] ? title->value : fallback.c_str()),
            utf8String(env, language ? language->value : "und")
        };
        jbyteArray headers = env->NewByteArray(parameters->extradata_size);
        if (headers && parameters->extradata_size > 0) {
            env->SetByteArrayRegion(headers, 0, parameters->extradata_size,
                    reinterpret_cast<const jbyte*>(parameters->extradata));
        }
        const AVCodecDescriptor* descriptor = avcodec_descriptor_get(parameters->codec_id);
        jobject item = nullptr;
        if (!env->ExceptionCheck() && headers) {
            item = env->NewObject(type, constructor, static_cast<jint>(i),
                    strings[0], strings[1], strings[2], strings[3],
                    static_cast<jboolean>((stream->disposition & AV_DISPOSITION_DEFAULT) != 0),
                    static_cast<jboolean>((stream->disposition & AV_DISPOSITION_FORCED) != 0),
                    static_cast<jboolean>(descriptor && (descriptor->props & AV_CODEC_PROP_BITMAP_SUB)),
                    headers);
            if (item) env->SetObjectArrayElement(result, row++, item);
        }
        if (item) env->DeleteLocalRef(item);
        if (headers) env->DeleteLocalRef(headers);
        for (jstring text : strings) if (text) env->DeleteLocalRef(text);
        if (env->ExceptionCheck()) { env->DeleteLocalRef(type); return nullptr; }
    }
    env->DeleteLocalRef(type);
    return result;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nativeSelectSubtitle)(
        JNIEnv* env, jclass type, jlong handle, jint index) {
    auto* demux = from(handle);
    if (index < 0 || index >= static_cast<int>(demux->format->nb_streams)
            || demux->format->streams[index]->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE) {
        fail(env, "Not a native subtitle stream index");
        return;
    }
    JNI_METHOD(nativeSelect)(env, type, handle, index);
    // A dedicated subtitle reader need not allocate packets for audio/video.
    for (unsigned i = 0; i < demux->format->nb_streams; i++) {
        demux->format->streams[i]->discard = static_cast<int>(i) == index
                ? AVDISCARD_DEFAULT : AVDISCARD_ALL;
    }
}

extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(nativeDuration)(
        JNIEnv* env, jclass, jlong handle) {
    auto* demux = from(handle);
    int result = ensurePacket(demux);
    if (result == AVERROR_EOF) return 0;
    if (result < 0) { fail(env, "Read packet duration", result); return 0; }
    AVRational timebase = demux->filter ? demux->filter->time_base_out
            : demux->format->streams[demux->selected]->time_base;
    return av_rescale_q(demux->packet->duration, timebase, AVRational{1, 1000000});
}

extern "C" JNIEXPORT jint JNICALL JNI_METHOD(nativeRead)(
        JNIEnv* env, jclass, jlong handle, jobject target, jint offset) {
    auto* demux = from(handle);
    int result = ensurePacket(demux);
    if (result == AVERROR_EOF) return -1;
    if (result < 0) { fail(env, "Read packet", result); return -1; }
    auto* bytes = static_cast<uint8_t*>(env->GetDirectBufferAddress(target));
    jlong capacity = env->GetDirectBufferCapacity(target);
    if (!bytes || offset < 0 || capacity < offset || demux->packet->size > capacity - offset) {
        fail(env, "Codec input buffer is too small for the packet"); return -1;
    }
    memcpy(bytes + offset, demux->packet->data, demux->packet->size);
    return demux->packet->size;
}

extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(nativeTime)(
        JNIEnv* env, jclass, jlong handle) {
    auto* demux = from(handle);
    int result = ensurePacket(demux);
    if (result == AVERROR_EOF) return -1;
    if (result < 0) { fail(env, "Read packet timestamp", result); return -1; }
    int64_t pts = demux->packet->pts == AV_NOPTS_VALUE ? demux->packet->dts : demux->packet->pts;
    if (pts == AV_NOPTS_VALUE) { fail(env, "Packet has no timestamp"); return -1; }
    AVRational timebase = demux->filter ? demux->filter->time_base_out
            : demux->format->streams[demux->selected]->time_base;
    return av_rescale_q(pts, timebase, AVRational{1, 1000000});
}

extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nativeAdvance)(
        JNIEnv* env, jclass, jlong handle) {
    auto* demux = from(handle);
    av_packet_unref(demux->packet);
    demux->cached = false;
    int result = ensurePacket(demux);
    if (result < 0 && result != AVERROR_EOF) fail(env, "Advance packet", result);
    return result >= 0;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nativeSeek)(
        JNIEnv* env, jclass, jlong handle, jlong timeUs, jint mode) {
    auto* demux = from(handle);
    int reference = av_find_best_stream(demux->format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (reference < 0) reference = demux->selected;
    if (reference < 0) { fail(env, "Select a stream before seeking"); return; }
    int64_t target = av_rescale_q(timeUs, AVRational{1, 1000000},
            demux->format->streams[reference]->time_base);
    int64_t minimum = mode == 1 ? target : INT64_MIN;
    int64_t maximum = mode == 0 ? target : INT64_MAX;
    int result = avformat_seek_file(demux->format, reference, minimum, target, maximum, 0);
    if (result < 0) { fail(env, "Seek container", result); return; }
    if (demux->filter) av_bsf_flush(demux->filter);
    av_packet_unref(demux->packet);
    demux->cached = demux->inputEof = demux->filterFlushed = false;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nativeClose)(JNIEnv*, jclass, jlong handle) {
    delete from(handle);
}
