#include <jni.h>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "net.h"

namespace {

struct NcnnHolder {
    ncnn::Net net;
    std::string param_storage;
    std::vector<unsigned char> bin_storage;
    int threads = 2;
};

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_cameramatch_vision_NativeNcnn_nativeCreate(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray param_bytes,
    jbyteArray bin_bytes,
    jint threads
) {
    if (!param_bytes || !bin_bytes) return 0;
    const jsize param_len = env->GetArrayLength(param_bytes);
    const jsize bin_len = env->GetArrayLength(bin_bytes);
    if (param_len <= 0 || bin_len <= 0) return 0;

    auto holder = std::make_unique<NcnnHolder>();
    holder->param_storage.resize(static_cast<size_t>(param_len) + 1);
    env->GetByteArrayRegion(
        param_bytes, 0, param_len, reinterpret_cast<jbyte*>(holder->param_storage.data())
    );
    holder->param_storage[static_cast<size_t>(param_len)] = '\0';

    holder->bin_storage.resize(static_cast<size_t>(bin_len));
    env->GetByteArrayRegion(
        bin_bytes, 0, bin_len, reinterpret_cast<jbyte*>(holder->bin_storage.data())
    );

    holder->threads = threads > 0 ? threads : 2;
    holder->net.opt.use_vulkan_compute = false;
    holder->net.opt.num_threads = holder->threads;
    holder->net.opt.use_fp16_packed = true;
    holder->net.opt.use_fp16_storage = true;
    holder->net.opt.use_fp16_arithmetic = true;

    if (holder->net.load_param_mem(holder->param_storage.c_str()) != 0) {
        return 0;
    }
    if (holder->net.load_model(holder->bin_storage.data()) <= 0) {
        return 0;
    }
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_cameramatch_vision_NativeNcnn_nativeRun(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jobject bgr_direct_buffer,
    jint width,
    jint height,
    jfloatArray out_pred,
    jfloatArray out_proto
) {
    if (handle == 0 || !bgr_direct_buffer || !out_pred || !out_proto) return JNI_FALSE;
    auto* bgr = static_cast<const unsigned char*>(env->GetDirectBufferAddress(bgr_direct_buffer));
    const jlong bgr_cap = env->GetDirectBufferCapacity(bgr_direct_buffer);
    if (!bgr || bgr_cap < static_cast<jlong>(width) * height * 3) return JNI_FALSE;

    auto* holder = reinterpret_cast<NcnnHolder*>(handle);
    ncnn::Mat in = ncnn::Mat::from_pixels(bgr, ncnn::Mat::PIXEL_BGR2RGB, width, height);
    const float norm[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    in.substract_mean_normalize(nullptr, norm);

    ncnn::Extractor ex = holder->net.create_extractor();
    ex.set_light_mode(true);
    if (ex.input("in0", in) != 0) return JNI_FALSE;

    ncnn::Mat pred, proto;
    if (ex.extract("out0", pred) != 0) return JNI_FALSE;
    if (ex.extract("out1", proto) != 0) return JNI_FALSE;

    const jsize pred_len = env->GetArrayLength(out_pred);
    const jsize proto_len = env->GetArrayLength(out_proto);
    const size_t pred_elems = static_cast<size_t>(pred.w) * pred.h * pred.c;
    const size_t proto_elems = static_cast<size_t>(proto.w) * proto.h * proto.c;
    if (pred_elems > static_cast<size_t>(pred_len) || proto_elems > static_cast<size_t>(proto_len)) {
        return JNI_FALSE;
    }

    jfloat* dst_pred = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(out_pred, nullptr));
    if (!dst_pred) return JNI_FALSE;
    for (int y = 0; y < pred.h; ++y) {
        std::memcpy(dst_pred + y * pred.w, pred.row(y), static_cast<size_t>(pred.w) * sizeof(float));
    }
    env->ReleasePrimitiveArrayCritical(out_pred, dst_pred, 0);

    jfloat* dst_proto = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(out_proto, nullptr));
    if (!dst_proto) return JNI_FALSE;
    const size_t plane = static_cast<size_t>(proto.w) * proto.h;
    for (int c = 0; c < proto.c; ++c) {
        const ncnn::Mat ch = proto.channel(c);
        for (int y = 0; y < proto.h; ++y) {
            std::memcpy(
                dst_proto + static_cast<size_t>(c) * plane + static_cast<size_t>(y) * proto.w,
                ch.row(y),
                static_cast<size_t>(proto.w) * sizeof(float)
            );
        }
    }
    env->ReleasePrimitiveArrayCritical(out_proto, dst_proto, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_cameramatch_vision_NativeNcnn_nativeDestroy(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0) return;
    delete reinterpret_cast<NcnnHolder*>(handle);
}
