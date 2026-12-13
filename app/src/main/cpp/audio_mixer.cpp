#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace {

constexpr float kMixGain = 0.7F;
constexpr float kKnee = 0.75F;

float softLimit(float value) {
    const float normalized = value / 32768.0F;
    const float magnitude = std::fabs(normalized);
    float limited = normalized;
    if (magnitude > kKnee) {
        const float curve = kKnee + (1.0F - kKnee) *
                std::tanh((magnitude - kKnee) / (1.0F - kKnee));
        limited = std::copysign(curve, normalized);
    }

    const auto quantized = static_cast<int32_t>(limited * 32767.0F);
    return static_cast<float>(std::clamp(quantized, -32768, 32767));
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_smoothrec_app_audio_NativeAudioMixer_nativeMix(
        JNIEnv* env,
        jobject /* receiver */,
        jshortArray leftArray,
        jshortArray rightArray,
        jint leftCount,
        jint rightCount,
        jshortArray outputArray,
        jint count) {
    if (leftArray == nullptr || rightArray == nullptr || outputArray == nullptr || count < 0) {
        return JNI_FALSE;
    }

    const jsize leftLength = env->GetArrayLength(leftArray);
    const jsize rightLength = env->GetArrayLength(rightArray);
    const jsize outputLength = env->GetArrayLength(outputArray);
    if (leftCount < 0 || rightCount < 0 || leftCount > leftLength ||
            rightCount > rightLength || count > outputLength ||
            count > std::max(leftCount, rightCount)) {
        return JNI_FALSE;
    }
    if (count == 0) return JNI_TRUE;

    // Get*ArrayElements permits obtaining the next array; Critical forbids other JNI calls
    // while an array is pinned, which makes holding three audio arrays unsafe.
    jshort* left = env->GetShortArrayElements(leftArray, nullptr);
    if (left == nullptr) return JNI_FALSE;
    jshort* right = env->GetShortArrayElements(rightArray, nullptr);
    if (right == nullptr) {
        env->ReleaseShortArrayElements(leftArray, left, JNI_ABORT);
        return JNI_FALSE;
    }
    jshort* output = env->GetShortArrayElements(outputArray, nullptr);
    if (output == nullptr) {
        env->ReleaseShortArrayElements(rightArray, right, JNI_ABORT);
        env->ReleaseShortArrayElements(leftArray, left, JNI_ABORT);
        return JNI_FALSE;
    }

    for (jint i = 0; i < count; ++i) {
        const float l = i < leftCount ? static_cast<float>(left[i]) : 0.0F;
        const float r = i < rightCount ? static_cast<float>(right[i]) : 0.0F;
        const float mixed = softLimit(l * kMixGain + r * kMixGain);
        output[i] = static_cast<jshort>(mixed);
    }

    env->ReleaseShortArrayElements(outputArray, output, 0);
    env->ReleaseShortArrayElements(rightArray, right, JNI_ABORT);
    env->ReleaseShortArrayElements(leftArray, left, JNI_ABORT);
    return JNI_TRUE;
}
