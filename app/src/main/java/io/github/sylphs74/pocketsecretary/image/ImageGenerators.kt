package io.github.sylphs74.pocketsecretary.image

import io.github.sylphs74.pocketsecretary.llm.UsageMeter
import android.graphics.Bitmap
import android.util.Base64
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.ImageProvider
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.llm.requireKey
import io.github.sylphs74.pocketsecretary.net.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** 参照画像＋指示から 1 枚の画像を作る。 */
interface ImageGenerator {
    val name: String
    suspend fun edit(reference: Bitmap, prompt: String): Bitmap
}

object ImageGenerators {
    fun create(s: AppSettings): ImageGenerator = when (s.imageProvider) {
        ImageProvider.OPENAI -> OpenAiImageGenerator(s.keyFor(Provider.OPENAI), s.imageModel)
        ImageProvider.GEMINI -> GeminiImageGenerator(s.keyFor(Provider.GEMINI), s.imageModel)
    }
}

/** 使用量の記録での分類（マスコットの画像づくり・服の範囲づくり）。 */
private const val CATEGORY = "画像の作成"

/** OpenAI Image API（POST /v1/images/edits、GPT Image 系）。 */
class OpenAiImageGenerator(private val apiKey: String, private val model: String) : ImageGenerator {
    override val name = "OpenAI"

    override suspend fun edit(reference: Bitmap, prompt: String): Bitmap {
        requireKey(apiKey, "OpenAI")
        val png = Imaging.pngBytes(Imaging.scaleToMaxSide(reference, 1536))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("size", "1024x1536")
            .addFormDataPart("n", "1")
            .addFormDataPart("image[]", "reference.png", png.toRequestBody("image/png".toMediaType()))
            .build()
        val res = Http.postMultipart("https://api.openai.com/v1/images/edits", body, mapOf("Authorization" to "Bearer $apiKey"))
        UsageMeter.record(model, res, CATEGORY, countCall = true)
        val item = res.optJSONArray("data")?.optJSONObject(0) ?: throw IOException("画像が返ってきませんでした")
        val b64 = item.optString("b64_json")
        if (b64.isBlank()) throw IOException("画像データがありません")
        return Imaging.decodeBytes(Base64.decode(b64, Base64.DEFAULT)) ?: throw IOException("画像を読み込めませんでした")
    }
}

/** Gemini のネイティブ画像生成（Nano Banana、generateContent に IMAGE モダリティ）。 */
class GeminiImageGenerator(private val apiKey: String, private val model: String) : ImageGenerator {
    override val name = "Gemini"

    override suspend fun edit(reference: Bitmap, prompt: String): Bitmap {
        requireKey(apiKey, "Gemini")
        val png = Imaging.pngBytes(Imaging.scaleToMaxSide(reference, 1536))
        val parts = JSONArray()
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/png").put("data", Base64.encodeToString(png, Base64.NO_WRAP))))
            .put(JSONObject().put("text", prompt))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                    .put("imageConfig", JSONObject().put("aspectRatio", "2:3")),
            )
        val id = model.removePrefix("models/")
        val res = Http.postJson(
            "https://generativelanguage.googleapis.com/v1beta/models/$id:generateContent",
            body,
            mapOf("x-goog-api-key" to apiKey),
        )
        UsageMeter.record(id, res, CATEGORY, countCall = true)
        val outParts = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        var note = ""
        if (outParts != null) {
            for (i in 0 until outParts.length()) {
                val p = outParts.optJSONObject(i) ?: continue
                val data = (p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data"))?.optString("data")
                if (!data.isNullOrBlank()) {
                    return Imaging.decodeBytes(Base64.decode(data, Base64.DEFAULT)) ?: throw IOException("画像を読み込めませんでした")
                }
                if (p.has("text")) note = p.optString("text")
            }
        }
        val reason = res.optJSONArray("candidates")?.optJSONObject(0)?.optString("finishReason").orEmpty()
        throw IOException("Gemini が画像を返しませんでした${if (reason.isNotBlank()) "（$reason）" else ""}${if (note.isNotBlank()) ": ${note.take(120)}" else ""}")
    }
}

/** ポケットセクレタリー用の指示文。 */
object MascotPrompts {
    /** 服の範囲を作るため、服だけを緑一色で塗らせる（位置・大きさは変えさせない）。 */
    const val OUTFIT_MASK =
        "Edit this exact image. Repaint ONLY the character's clothing (all garments: tops, jackets, coats, dresses, skirts, pants, " +
            "sleeves, belts, sashes and other fabric parts of the outfit) with one flat, solid, pure green color #00FF00 — no shading, no texture, no outlines. " +
            "Do NOT paint the hair, skin, face, eyes, hands, shoes, headset or other accessories. Keep everything else exactly as it is, " +
            "including the white background. Do not move, resize, crop, rotate or redraw the character; keep the same pose, position and framing pixel for pixel."
    data class BaseOptions(
        val fullBody: Boolean = true,
        val chibi: Boolean = false,
        val extra: String = "",
    )

    private const val KEEP =
        "Keep the SAME character: identical face, hairstyle, eye color, outfit, colors and art style as the reference image."
    private const val BG =
        "Exactly one character, centered, with a plain solid pure white (#FFFFFF) background. No text, no logo, no frame, no ground shadow, no other objects unless required by the pose."

    fun base(o: BaseOptions): String = buildString {
        append("Create a clean character sprite for a desktop mascot based on the character in the reference image. ")
        append(KEEP).append(' ')
        if (o.fullBody) {
            append("Show the ENTIRE body from the top of the head to the feet. ")
            append("If parts of the body are missing or cropped in the reference (for example only the upper body is visible), ")
            append("invent the missing parts (legs, feet, hands, the rest of the outfit) so that they match the existing design naturally. ")
        }
        if (o.chibi) append("Render the character as a cute chibi / super-deformed mascot, about 2.5 heads tall, while keeping its recognizable features. ")
        append("Standing pose facing the viewer with a friendly expression. ")
        append(BG)
        if (o.extra.isNotBlank()) append("\nAdditional instructions: ").append(o.extra.trim())
    }

    fun pose(poseDescription: String, fullBody: Boolean): String = buildString {
        append("Draw the same character as in the reference image, now ").append(poseDescription.trim().trimEnd('.')).append(". ")
        append(KEEP).append(' ')
        if (fullBody) append("Keep the whole body visible in the frame. ")
        append(BG)
    }
}
