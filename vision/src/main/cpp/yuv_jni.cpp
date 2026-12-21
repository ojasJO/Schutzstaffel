#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_cameramatch_vision_NativeYuv_pack(
    JNIEnv* env, jclass, jobject map_buffer, jint samples, jobject y_buffer,
    jobject u_buffer, jobject v_buffer, jobject lookup_buffer, jbyte padding,
    jobject output_buffer) {
    const auto* map = static_cast<const std::int32_t*>(env->GetDirectBufferAddress(map_buffer));
    const auto* y = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(y_buffer));
    const auto* u = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(u_buffer));
    const auto* v = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(v_buffer));
    const auto* lookup = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(lookup_buffer));
    auto* output = static_cast<std::uint8_t*>(env->GetDirectBufferAddress(output_buffer));
    const auto output_size = env->GetDirectBufferCapacity(output_buffer);
    if (!map || !y || !u || !v || !lookup || !output || samples < 0 || output_size < 3 ||
        env->GetDirectBufferCapacity(map_buffer) < static_cast<jlong>(samples) * 16 ||
        env->GetDirectBufferCapacity(lookup_buffer) < 256) {
        return JNI_FALSE;
    }
    const auto y_size = env->GetDirectBufferCapacity(y_buffer);
    const auto u_size = env->GetDirectBufferCapacity(u_buffer);
    const auto v_size = env->GetDirectBufferCapacity(v_buffer);
    std::memset(output, static_cast<unsigned char>(padding), static_cast<std::size_t>(output_size));
    for (jint i = 0; i < samples; ++i, map += 4) {
        const auto dst = map[0];
        const auto yi = map[1];
        const auto ui = map[2];
        const auto vi = map[3];
        if (dst < 0 || dst > output_size - 3 || yi < 0 || yi >= y_size ||
            ui < 0 || ui >= u_size || vi < 0 || vi >= v_size) {
            return JNI_FALSE;
        }
        const int l = 298 * std::max(0, y[yi] - 16);
        const int cb = u[ui] - 128;
        const int cr = v[vi] - 128;
        // Negative channels clamp to zero regardless of signed rounding.
        output[dst] = lookup[std::clamp((l + 516 * cb + 128) / 256, 0, 255)];
        output[dst + 1] = lookup[std::clamp((l - 100 * cb - 208 * cr + 128) / 256, 0, 255)];
        output[dst + 2] = lookup[std::clamp((l + 409 * cr + 128) / 256, 0, 255)];
    }
    return JNI_TRUE;
}
