#include <jni.h>

#include <memory>
#include <string>
#include <vector>

#include "net.h"

namespace {

struct Holder {
    ncnn::Net net;
    // NCNN may keep pointers into the weights for as long as the network lives.
    std::vector<unsigned char> weights;
};

std::vector<unsigned char> read(JNIEnv* env, jbyteArray source) {
    std::vector<unsigned char> bytes(static_cast<std::size_t>(env->GetArrayLength(source)));
    env->GetByteArrayRegion(source, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    return bytes;
}

// Copies the rows of a matrix one after another. The array must hold exactly as many values.
bool write(JNIEnv* env, const ncnn::Mat& source, jfloatArray target) {
    const auto size = static_cast<jlong>(source.w) * source.h * source.c;
    if (!target || source.elemsize != sizeof(float) || size != env->GetArrayLength(target)) return false;
    const jsize plane = source.w * source.h;
    for (int c = 0; c < source.c; ++c) env->SetFloatArrayRegion(target, c * plane, plane, source.channel(c));
    return !env->ExceptionCheck();
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_cameramatch_vision_NativeNcnn_create(JNIEnv* env, jclass, jbyteArray graph, jbyteArray weights, jint threads) {
    auto holder = std::make_unique<Holder>();
    holder->net.opt.use_vulkan_compute = false;
    holder->net.opt.num_threads = threads;
    const auto text = read(env, graph);
    holder->weights = read(env, weights);
    if (holder->net.load_param_mem(std::string(text.begin(), text.end()).c_str()) != 0) return 0;
    if (holder->net.load_model(holder->weights.data()) != holder->weights.size()) return 0;
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_cameramatch_vision_NativeNcnn_run(
    JNIEnv* env, jclass, jlong handle, jobject pixels, jint width, jint height, jobjectArray outputs) {
    const auto* bgr = static_cast<const unsigned char*>(env->GetDirectBufferAddress(pixels));
    if (!handle || !bgr || env->GetDirectBufferCapacity(pixels) < static_cast<jlong>(width) * height * 3) return JNI_FALSE;
    auto input = ncnn::Mat::from_pixels(bgr, ncnn::Mat::PIXEL_BGR, width, height);
    constexpr float mean[] = {103.53f, 116.28f, 123.675f};
    constexpr float scale[] = {1 / 57.375f, 1 / 57.12f, 1 / 58.395f};
    input.substract_mean_normalize(mean, scale);
    auto extractor = reinterpret_cast<Holder*>(handle)->net.create_extractor();
    if (extractor.input("in0", input) != 0) return JNI_FALSE;
    for (jsize i = 0; i < env->GetArrayLength(outputs); ++i) {
        ncnn::Mat output;
        if (extractor.extract(("out" + std::to_string(i)).c_str(), output) != 0) return JNI_FALSE;
        const auto target = static_cast<jfloatArray>(env->GetObjectArrayElement(outputs, i));
        const bool written = write(env, output, target);
        env->DeleteLocalRef(target);
        if (!written) return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_cameramatch_vision_NativeNcnn_destroy(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<Holder*>(handle);
}
