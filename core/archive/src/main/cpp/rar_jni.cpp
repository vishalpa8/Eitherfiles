// JNI bridge between RarNative/RarCallbacks (Kotlin) and the UnRAR library.
//
// UnRAR only decodes here: archives are processed in test mode and every decompressed byte is
// handed to RarCallbacks.onData, so the Kotlin side alone decides file names, folders and limits.
// UnRAR keeps error state in a global, so the Kotlin side runs one archive at a time.

#include <jni.h>

#include <algorithm>
#include <clocale>
#include <cstdint>
#include <cstring>
#include <cwchar>
#include <string>

#include "raros.hpp"
#include "dll.hpp"

namespace {

constexpr jsize kChunk = 256 * 1024;
constexpr size_t kLongName = 32768;

jmethodID gPassword;
jmethodID gOnData;
jmethodID gMissingVolume;

struct Session {
    JNIEnv *env = nullptr;
    jobject callbacks = nullptr;  // global ref
    jbyteArray buffer = nullptr;  // global ref
    bool failed = false;          // Java threw or asked to stop; nothing more is called
    HANDLE handle = nullptr;
    RARHeaderDataEx header{};
    wchar_t longName[kLongName]{};
};

std::wstring toWide(JNIEnv *env, jstring s) {
    std::wstring out;
    if (s == nullptr) return out;
    const jsize len = env->GetStringLength(s);
    const jchar *chars = env->GetStringChars(s, nullptr);
    if (chars == nullptr) return out;
    out.reserve(len);
    for (jsize i = 0; i < len; i++) {
        uint32_t c = chars[i];
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < len && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            c = 0x10000 + ((c - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
            i++;
        } else if (c >= 0xD800 && c <= 0xDFFF) {
            c = 0xFFFD;
        }
        out.push_back(static_cast<wchar_t>(c));
    }
    env->ReleaseStringChars(s, chars);
    return out;
}

jstring toJava(JNIEnv *env, const wchar_t *s) {
    std::u16string out;
    for (; *s != 0; s++) {
        uint32_t c = static_cast<uint32_t>(*s);
        if (c > 0x10FFFF || (c >= 0xD800 && c <= 0xDFFF)) c = 0xFFFD;
        if (c >= 0x10000) {
            c -= 0x10000;
            out.push_back(static_cast<char16_t>(0xD800 + (c >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00 + (c & 0x3FF)));
        } else {
            out.push_back(static_cast<char16_t>(c));
        }
    }
    return env->NewString(reinterpret_cast<const jchar *>(out.data()), static_cast<jsize>(out.size()));
}

bool threw(Session *s) {
    if (s->env->ExceptionCheck()) s->failed = true;
    return s->failed;
}

int CALLBACK onRar(UINT msg, LPARAM userData, LPARAM p1, LPARAM p2) {
    auto *s = reinterpret_cast<Session *>(userData);
    if (s == nullptr || s->failed) return -1;
    JNIEnv *env = s->env;
    switch (msg) {
        case UCM_NEEDPASSWORDW: {
            auto *dest = reinterpret_cast<wchar_t *>(p1);
            const auto size = static_cast<size_t>(p2);
            auto password = static_cast<jstring>(env->CallObjectMethod(s->callbacks, gPassword));
            if (threw(s) || password == nullptr || size == 0) return -1;
            std::wstring wide = toWide(env, password);
            env->DeleteLocalRef(password);
            if (wide.empty()) return -1;
            const size_t n = std::min(wide.size(), size - 1);
            wmemcpy(dest, wide.data(), n);
            dest[n] = 0;
            std::fill(wide.begin(), wide.end(), L'\0');
            return 1;
        }
        case UCM_PROCESSDATA: {
            auto *data = reinterpret_cast<const jbyte *>(p1);
            auto remaining = static_cast<size_t>(p2);
            while (remaining > 0) {
                const auto n = static_cast<jsize>(std::min(remaining, static_cast<size_t>(kChunk)));
                env->SetByteArrayRegion(s->buffer, 0, n, data);
                const jboolean keep = env->CallBooleanMethod(s->callbacks, gOnData, s->buffer, n);
                if (threw(s) || !keep) {
                    s->failed = true;
                    return -1;
                }
                data += n;
                remaining -= static_cast<size_t>(n);
            }
            return 1;
        }
        case UCM_CHANGEVOLUMEW: {
            if (p2 == RAR_VOL_NOTIFY) return 1;
            // RAR_VOL_ASK: the next part isn't there.
            jstring name = toJava(env, reinterpret_cast<const wchar_t *>(p1));
            env->CallVoidMethod(s->callbacks, gMissingVolume, name);
            env->DeleteLocalRef(name);
            threw(s);
            return -1;
        }
        case UCM_CHANGEVOLUME:
            // Sent after the wide notification on every part change; declining it aborts the read.
            return p2 == RAR_VOL_NOTIFY ? 1 : -1;
        case UCM_LARGEDICT:
            return 0;  // Dictionaries over UnRAR's limit are never allowed.
        default:
            return -1;  // The ANSI password request, only asked when the wide one declines.
    }
}

void release(JNIEnv *env, Session *s) {
    if (s->callbacks != nullptr) env->DeleteGlobalRef(s->callbacks);
    if (s->buffer != nullptr) env->DeleteGlobalRef(s->buffer);
    delete s;
}

Session *sessionOf(JNIEnv *env, jlong handle) {
    auto *s = reinterpret_cast<Session *>(handle);
    s->env = env;
    return s;
}

jlong nativeOpen(JNIEnv *env, jclass, jstring path, jint mode, jint maxAllocateMb, jobject callbacks, jintArray out) {
    auto *s = new Session();
    s->env = env;
    s->callbacks = env->NewGlobalRef(callbacks);
    jbyteArray buffer = env->NewByteArray(kChunk);
    if (buffer == nullptr) {
        release(env, s);
        return 0;
    }
    s->buffer = static_cast<jbyteArray>(env->NewGlobalRef(buffer));
    env->DeleteLocalRef(buffer);

    std::wstring name = toWide(env, path);
    RAROpenArchiveDataEx data{};
    data.ArcNameW = name.data();
    data.OpenMode = static_cast<unsigned int>(mode);
    data.Callback = onRar;
    data.UserData = reinterpret_cast<LPARAM>(s);
    data.MaxAllocate = static_cast<unsigned int>(maxAllocateMb);
    s->handle = RAROpenArchiveEx(&data);

    const jint result[2] = {static_cast<jint>(data.OpenResult), static_cast<jint>(data.Flags)};
    if (!env->ExceptionCheck()) env->SetIntArrayRegion(out, 0, 2, result);
    if (s->handle == nullptr) {
        release(env, s);
        return 0;
    }
    return reinterpret_cast<jlong>(s);
}

jstring nativeReadHeader(JNIEnv *env, jclass, jlong handle, jlongArray out) {
    Session *s = sessionOf(env, handle);
    std::memset(&s->header, 0, sizeof(s->header));
    s->longName[0] = 0;
    s->header.FileNameEx = s->longName;
    s->header.FileNameExSize = kLongName;
    const int code = RARReadHeaderEx(s->handle, &s->header);
    if (env->ExceptionCheck()) return nullptr;
    const RARHeaderDataEx &h = s->header;
    const jlong values[7] = {
        code,
        static_cast<jlong>(h.Flags),
        static_cast<jlong>((static_cast<uint64_t>(h.UnpSizeHigh) << 32) | h.UnpSize),
        static_cast<jlong>((static_cast<uint64_t>(h.PackSizeHigh) << 32) | h.PackSize),
        static_cast<jlong>((static_cast<uint64_t>(h.MtimeHigh) << 32) | h.MtimeLow),
        static_cast<jlong>(h.RedirType),
        static_cast<jlong>(h.DictSize),
    };
    env->SetLongArrayRegion(out, 0, 7, values);
    if (code != ERAR_SUCCESS) return nullptr;
    return toJava(env, s->longName[0] != 0 ? s->longName : h.FileNameW);
}

jint nativeProcess(JNIEnv *env, jclass, jlong handle, jint operation) {
    Session *s = sessionOf(env, handle);
    return RARProcessFileW(s->handle, operation, nullptr, nullptr);
}

void nativeClose(JNIEnv *env, jclass, jlong handle) {
    Session *s = sessionOf(env, handle);
    RARCloseArchive(s->handle);
    release(env, s);
}

const JNINativeMethod kMethods[] = {
    {"nativeOpen", "(Ljava/lang/String;IILapp/aetherfiles/core/archive/RarCallbacks;[I)J", reinterpret_cast<void *>(nativeOpen)},
    {"nativeReadHeader", "(J[J)Ljava/lang/String;", reinterpret_cast<void *>(nativeReadHeader)},
    {"nativeProcess", "(JI)I", reinterpret_cast<void *>(nativeProcess)},
    {"nativeClose", "(J)V", reinterpret_cast<void *>(nativeClose)},
};

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    // UnRAR turns wide archive paths into bytes with wcsrtombs, which must produce UTF-8.
    setlocale(LC_CTYPE, "C.UTF-8");
    jclass callbacks = env->FindClass("app/aetherfiles/core/archive/RarCallbacks");
    if (callbacks == nullptr) return JNI_ERR;
    gPassword = env->GetMethodID(callbacks, "password", "()Ljava/lang/String;");
    gOnData = env->GetMethodID(callbacks, "onData", "([BI)Z");
    gMissingVolume = env->GetMethodID(callbacks, "missingVolume", "(Ljava/lang/String;)V");
    if (gPassword == nullptr || gOnData == nullptr || gMissingVolume == nullptr) return JNI_ERR;
    jclass native = env->FindClass("app/aetherfiles/core/archive/RarNative");
    if (native == nullptr) return JNI_ERR;
    if (env->RegisterNatives(native, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) return JNI_ERR;
    return JNI_VERSION_1_6;
}
