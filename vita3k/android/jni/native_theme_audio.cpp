#include <codec/at9_file.h>

#include <jni.h>

#include <string>
#include <vector>

extern "C" {

// Decodes the music of a Vita theme (.at9). Result: [channels, sampleRate / 100, pcm...], or null.
JNIEXPORT jshortArray JNICALL
Java_org_vita3k_emulator_NativeLib_decodeAt9(JNIEnv *env, jclass, jstring path_str) {
    if (!path_str)
        return nullptr;
    const char *chars = env->GetStringUTFChars(path_str, nullptr);
    if (!chars)
        return nullptr;
    const std::string path(chars);
    env->ReleaseStringUTFChars(path_str, chars);

    std::vector<int16_t> pcm;
    int rate = 0, channels = 0;
    if (!codec::decode_at9_file(path, pcm, rate, channels, 120))
        return nullptr;

    jshortArray out = env->NewShortArray(static_cast<jsize>(pcm.size() + 2));
    if (!out)
        return nullptr;
    const jshort head[2] = { static_cast<jshort>(channels), static_cast<jshort>(rate / 100) };
    env->SetShortArrayRegion(out, 0, 2, head);
    env->SetShortArrayRegion(out, 2, static_cast<jsize>(pcm.size()), pcm.data());
    return out;
}

} // extern "C"
