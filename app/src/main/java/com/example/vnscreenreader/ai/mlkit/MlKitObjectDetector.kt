package com.example.vnscreenreader.ai.mlkit

import android.graphics.Bitmap
import com.example.vnscreenreader.ai.DetectedBox
import com.example.vnscreenreader.ai.ObjectDetectorPort
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Phát hiện nhiều vật thể trong một ảnh bằng mô hình ML Kit chạy trên máy. Mẫu quickstart chính thức (googlesamples/mlkit) chú thích phụ thuộc
 * này là "bundled default classifier" (đóng gói sẵn trong APK, không cần mạng); trang tài liệu lại có một câu nói cần tải thư viện trước khi dùng.
 * Hai nguồn mâu thuẫn và CHƯA kiểm trên máy thật, nên người gọi phải chịu được việc [detect] ném lỗi (xem FrameProcessor).
 * Chỉ lấy VỊ TRÍ (hộp); không bật phân loại thô của ML Kit (chỉ vài nhóm lớn như "đồ gia dụng") vì tên vật thể do bộ gán nhãn
 * 400 nhãn quyết định trên vùng cắt, cho kết quả cụ thể hơn.
 */
class MlKitObjectDetector : ObjectDetectorPort {
    private val client = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
            .enableMultipleObjects()
            .build(),
    )

    override suspend fun detect(image: Bitmap): List<DetectedBox> {
        val objects = client.process(InputImage.fromBitmap(image, 0)).awaitResult()
        currentCoroutineContext().ensureActive()
        return objects.map { o -> o.boundingBox.let { DetectedBox(it.left, it.top, it.right, it.bottom) } }
    }

    override fun close() = client.close()
}
