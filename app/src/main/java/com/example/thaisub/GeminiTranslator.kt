package com.example.thaisub

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 무료 한도 등 사용량 제한에 걸렸을 때 (HTTP 429). */
class RateLimitException(message: String) : IOException(message)

/**
 * 오디오 조각을 Gemini에 보내서 바로 번역된 자막 한 줄을 받는다.
 * (음성 인식 + 번역을 한 번의 요청으로 처리)
 */
class GeminiTranslator(
    private val apiKey: String,
    private val model: String,
    private val srcLang: String,
    private val tgtLang: String,
) {
    private val history = ArrayDeque<String>()

    private val systemPrompt = """
        너는 영상 실시간 자막 번역가다. 입력 오디오는 영상에서 잘라낸 몇 초짜리 조각이고, 주로 ${srcLang}로 말한다.
        들리는 말을 자연스러운 ${tgtLang} 자막으로 번역해서 번역문만 출력해라.
        - 원문, 발음, 따옴표, 설명, 화자 표시는 쓰지 않는다.
        - 말소리가 없거나 음악·효과음만 있으면 '-' 하나만 출력한다. 들리지 않는 말을 지어내지 않는다.
        - 조각이 문장 중간에서 끊겼을 수 있다. 앞 자막을 참고해 자연스럽게 이어지게 번역하되, 앞 자막을 반복하지 않는다.
        - 짧고 읽기 쉽게 쓴다.
    """.trimIndent()

    /** 번역 결과를 돌려준다. 말이 없으면 빈 문자열. 실패하면 IOException. */
    fun translate(wav: ByteArray): String {
        val context = if (history.isEmpty()) "(없음)" else history.joinToString("\n")
        val userText = "앞 자막:\n$context\n\n위 규칙대로 이 오디오 조각을 번역해라."

        val parts = JSONArray()
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "audio/wav")
                        .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
                )
            )
            .put(JSONObject().put("text", userText))

        val body = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 429) throw RateLimitException(explainError(code, resp))
            if (code !in 200..299) throw IOException(explainError(code, resp))

            val text = clean(extractText(resp))
            if (text.isNotEmpty()) {
                history.addLast(text)
                while (history.size > 2) history.removeFirst()
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun extractText(resp: String): String {
        val parts = JSONObject(resp)
            .optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString()
    }

    private fun clean(raw: String): String {
        val lines = raw.lines()
            .map { it.trim().trim('"', '“', '”').trim() }
            .filter { it.isNotEmpty() && it != "-" && it != "—" }
        return lines.joinToString(" ")
    }

    private fun explainError(code: Int, resp: String): String {
        val msg = try {
            JSONObject(resp).getJSONObject("error").getString("message")
        } catch (e: Exception) {
            resp.take(150)
        }
        val hint = when (code) {
            400 -> "요청 오류(모델 이름 확인)"
            401, 403 -> "API 키를 확인하세요"
            404 -> "모델 이름이 없어요. 설정에서 모델을 바꿔보세요"
            429 -> "사용 한도 초과(무료 한도 또는 결제 확인)"
            else -> "서버 오류"
        }
        return "$hint [$code] ${msg.take(120)}"
    }
}
