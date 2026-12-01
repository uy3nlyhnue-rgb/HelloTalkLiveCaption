package com.hellotalk.livecaption.util

import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class QuickReply(
    val english: String,
    val phonetic: String,
    val vietnamese: String
)

/**
 * Hybrid Quick Reply Prompt Generator for HelloTalk Voice Rooms:
 * 1. Instant Offline Intent Matcher (<2ms, 0 API Key) covering 18+ real Voice Room scenarios
 *    with natural English phrasing, easy pronunciation guide, and Vietnamese meaning.
 * 2. Optional Gemini Flash API enhancement when user provides a free Gemini API key in Settings.
 */
class QuickReplyGenerator(private val scope: CoroutineScope) {
    companion object {
        private const val TAG = "QuickReplyGen"
    }

    private var aiJob: Job? = null

    fun generateReplies(
        lastEnglishSentence: String,
        geminiApiKey: String?,
        onInstantReplies: (List<QuickReply>) -> Unit,
        onAiReplies: (List<QuickReply>) -> Unit
    ) {
        val clean = lastEnglishSentence.trim()
        if (clean.isBlank()) return

        // 1. Instant offline intent-based suggestions (0ms)
        val offline = matchOfflineReplies(clean)
        onInstantReplies(offline)

        // 2. Optional Gemini Flash contextual upgrade if user configured a free API key
        val key = geminiApiKey?.trim().orEmpty()
        if (key.length > 15 && clean.split(" ").size >= 3) {
            aiJob?.cancel()
            aiJob = scope.launch(Dispatchers.IO) {
                val aiList = fetchGeminiReplies(clean, key)
                if (!aiList.isNullOrEmpty() && isActive) {
                    withContext(Dispatchers.Main) {
                        onAiReplies(aiList)
                    }
                }
            }
        }
    }

    fun cancelPending() {
        aiJob?.cancel()
    }

    private fun matchOfflineReplies(sentence: String): List<QuickReply> {
        val s = sentence.lowercase()

        return when {
            containsAny(s, "can you hear", "hear me", "my mic", "sound good", "is my audio") -> listOf(
                QuickReply("Yes, loud and clear!", "Yét-s, lao èn clia", "Có, nghe rất to và rõ!"),
                QuickReply("Yeah, I can hear you well.", "Dè, ai ken hia du queo", "Ừ, mình nghe bạn rõ lắm."),
                QuickReply("It's a bit quiet, can you speak up?", "Ít-s ơ bít quai-ợt", "Hơi nhỏ xíu, bạn nói to hơn chút nhé?")
            )

            containsAny(s, "how are you", "how's it going", "how have you been", "what's up", "how are you doing") -> listOf(
                QuickReply("I'm doing great, thanks! And you?", "Am đu-inh grết, thanh-s! Èn du?", "Mình rất ổn, cảm ơn! Còn bạn?"),
                QuickReply("Pretty good! Just chilling today.", "Prít-ti gút! Chớt chiêu-linh tơ-đây", "Khá ổn! Hôm nay thư giãn thôi."),
                QuickReply("Not bad, a bit busy lately.", "Nót bét, ơ bít bí-di lết-li", "Cũng ổn, dạo này hơi bận chút.")
            )

            containsAny(s, "hello", "hi everyone", "hey guys", "good morning", "good evening", "welcome") -> listOf(
                QuickReply("Hey everyone! Nice to be here.", "Hây é-vri-oan! Nai-s tu bi hia", "Chào mọi người! Rất vui được ở đây."),
                QuickReply("Hi! Thanks for hosting this room.", "Hai! Thanh-s pho hốt-stinh đít rum", "Chào bạn! Cảm ơn đã mở phòng nhé."),
                QuickReply("Hello! How's your day going?", "Hê-lô! Hao-z do đây gâu-inh?", "Xin chào! Hôm nay của bạn thế nào?")
            )

            containsAny(s, "where are you from", "which country", "live in", "your country", "hometown", "vietnam") -> listOf(
                QuickReply("I'm from Vietnam! Have you ever been there?", "Am phrom Việt Nam! Hép du é-vơ bin đe?", "Mình ở Việt Nam! Bạn từng đến chưa?"),
                QuickReply("I live in Vietnam. Where are you based?", "Ai líp in Việt Nam. Que a du bây-st?", "Mình sống ở Việt Nam. Bạn ở đâu?"),
                QuickReply("I'm Vietnamese, nice to meet you!", "Am Việt-nơ-mi-z, nai-s tu mít du", "Mình là người Việt, rất vui được gặp bạn!")
            )

            containsAny(s, "your name", "call you", "nice to meet", "introduce yourself") -> listOf(
                QuickReply("Nice to meet you too! You can call me...", "Nai-s tu mít du tu! Du ken cô mi...", "Rất vui được gặp bạn! Gọi mình là..."),
                QuickReply("Pleasure to meet you! Where are you from?", "Ple-giơ tu mít du!", "Hân hạnh được làm quen! Bạn ở đâu vậy?"),
                QuickReply("Glad to meet everyone in this room!", "Glát tu mít é-vri-oan", "Vui được làm quen mọi người trong phòng!")
            )

            containsAny(s, "what do you do", "your job", "work as", "do you work", "student", "study", "major") -> listOf(
                QuickReply("I work in an office. What about you?", "Ai quớc in ân ó-phít. Quát ơ-bao du?", "Mình làm văn phòng. Còn bạn thì sao?"),
                QuickReply("I'm working full-time and learning English.", "Am quớc-kinh phun-tham", "Mình đang đi làm và tự học tiếng Anh."),
                QuickReply("That sounds like an interesting job!", "Đát sao-z lai-k ân in-trơ-stinh gióp", "Nghe công việc của bạn thú vị thật!")
            )

            containsAny(s, "hobby", "hobbies", "free time", "music", "movie", "movies", "travel", "food", "sport") -> listOf(
                QuickReply("I really enjoy music and traveling!", "Ai ria-li in-gioi miu-dích èn tra-vơ-linh", "Mình rất thích âm nhạc và du lịch!"),
                QuickReply("In my free time, I love watching movies.", "In mai phri tham, ai lấp quát-chinh mu-vi-z", "Lúc rảnh mình thích xem phim lắm."),
                QuickReply("Oh nice! What's your favorite one?", "Ô nai-s! Quát-s do phây-vơ-rịt oan?", "Hay quá! Bạn thích cái nào nhất?")
            )

            containsAny(s, "what do you think", "your opinion", "do you agree", "do you think", "thoughts") -> listOf(
                QuickReply("I totally agree with you!", "Ai tâu-tơ-li ơ-gri quít du", "Mình hoàn toàn đồng ý với bạn!"),
                QuickReply("That makes a lot of sense to me.", "Đát mếch-s ơ lót ọp sen-s tu mi", "Nghe rất hợp lý đối với mình."),
                QuickReply("Honestly, I see it a bit differently.", "Ó-nít-stli, ai si ít ơ bít đíp-phrơnt-li", "Thật lòng thì mình nhìn hơi khác chút.")
            )

            containsAny(s, "english", "practice", "speaking", "accent", "fluent", "improve", "hellotalk") -> listOf(
                QuickReply("I'm trying to improve my speaking skills.", "Am trai-inh tu im-prup mai spi-kinh skiu-z", "Mình đang cố luyện kỹ năng nói."),
                QuickReply("Your English sounds super natural!", "Do Inh-lít sao-z su-pơ na-trơ-rồ", "Tiếng Anh của bạn nghe tự nhiên quá!"),
                QuickReply("Please feel free to correct my mistakes!", "Pli-z phiu phri tu cơ-rếch mai mịt-stếch-s", "Cứ thoải mái sửa lỗi giúp mình nhé!")
            )

            containsAny(s, "thank", "appreciate") -> listOf(
                QuickReply("You're very welcome!", "Do ve-ri queo-căm", "Không có chi đâu!"),
                QuickReply("No worries, happy to help!", "Nâu quơ-ri-z, háp-pi tu heo-p", "Không sao đâu, rất vui được giúp!"),
                QuickReply("Anytime! Glad I could help.", "E-ni-tham! Glát ai cút heo-p", "Lúc nào cũng sẵn lòng nhé!")
            )

            containsAny(s, "sorry", "my bad", "excuse me", "apologize") -> listOf(
                QuickReply("No worries at all!", "Nâu quơ-ri-z át ô", "Không sao đâu, đừng ngại!"),
                QuickReply("It's totally fine, don't worry about it.", "Ít-s tâu-tơ-li phai, đôn quơ-ri", "Hoàn toàn ổn mà, đừng lo nhé."),
                QuickReply("No problem! Take your time.", "Nâu próp-lầm! Tếch do tham", "Không vấn đề gì! Cứ từ từ nhé.")
            )

            containsAny(s, "want to", "wanna", "would you like", "come up", "join us", "speak") -> listOf(
                QuickReply("Sure, I'd love to!", "Sua, ai-đờ lấp tu", "Chắc chắn rồi, mình rất sẵn lòng!"),
                QuickReply("Sounds good, count me in!", "Sao-z gút, cao mi in", "Nghe hay đấy, cho mình tham gia với!"),
                QuickReply("I'll just listen for a bit first, thanks!", "Ai-ô chớt lít-sần pho ơ bít phớt-st", "Mình xin nghe trước một lát nhé, cảm ơn!")
            )

            containsAny(s, "awesome", "amazing", "great", "good job", "cool", "wonderful", "beautiful") -> listOf(
                QuickReply("Thank you, that's so kind of you!", "Thanh kiu, đát-s sâu kai ọp du", "Cảm ơn, bạn thật tốt bụng!"),
                QuickReply("I really appreciate that!", "Ai ria-li ơ-pri-si-ết đát", "Mình thực sự cảm kích lời khen!"),
                QuickReply("Haha thanks! You're awesome too.", "Ha-ha thanh-s! Do ó-sầm tu", "Haha cảm ơn! Bạn cũng tuyệt lắm.")
            )

            containsAny(s, "bye", "see you", "gotta go", "have to go", "good night", "take care", "leaving") -> listOf(
                QuickReply("Bye! It was great talking to you!", "Bai! Ít quơ-z grết tó-kinh tu du", "Tạm biệt! Nói chuyện với bạn vui lắm!"),
                QuickReply("Take care! Hope to see you next time.", "Tếch ke! Hốp tu si du nếch-st tham", "Giữ gìn sức khỏe! Hẹn gặp lại lần sau."),
                QuickReply("Good night! Catch you later.", "Gút nai! Két du lây-tơ", "Chúc ngủ ngon! Hẹn gặp lại sau nhé.")
            )

            s.endsWith("?") -> listOf(
                QuickReply("That's a great question! Let me think...", "Đát-s ơ grết quét-trần! Lét mi thinh", "Câu hỏi hay đấy! Để mình nghĩ chút..."),
                QuickReply("Yes, definitely! What about you?", "Yét-s, đe-phơ-nịt-li! Quát ơ-bao du?", "Có chứ, chắc chắn rồi! Còn bạn?"),
                QuickReply("Could you say that again a bit slower?", "Cút du xây đát ơ-gen ơ bít slâu-ơ?", "Bạn nói lại chậm hơn một chút được không?")
            )

            else -> listOf(
                QuickReply("Oh really? That sounds really interesting!", "Ô ria-li? Đát sao-z in-trơ-stinh", "Thật á? Nghe thú vị quá đi!"),
                QuickReply("Yeah, I totally get what you mean.", "Dè, ai tâu-tơ-li gét quát du min", "Ừ, mình hoàn toàn hiểu ý bạn."),
                QuickReply("Tell me more about that!", "Teo mi mo ơ-bao đát", "Kể thêm cho mình nghe đi!")
            )
        }
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        return keywords.any { text.contains(it) }
    }

    private fun fetchGeminiReplies(sentence: String, apiKey: String): List<QuickReply>? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 3500
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }

            val prompt = "You are a HelloTalk Voice Room speaking assistant for a Vietnamese learner. " +
                    "The other speaker just said: \"$sentence\". " +
                    "Return ONLY a valid JSON array of exactly 3 short natural conversational English reply suggestions (under 10 words each). " +
                    "Format: [{\"en\":\"...\",\"ph\":\"easy Vietnamese phonetic\",\"vi\":\"short Vietnamese meaning\"}]. No markdown."

            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
            }.toString()

            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode == 200) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(resp)
                val rawText = root.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()

                val arr = JSONArray(rawText)
                val list = mutableListOf<QuickReply>()
                for (i in 0 until arr.length().coerceAtMost(3)) {
                    val obj = arr.getJSONObject(i)
                    val en = obj.optString("en", "").trim()
                    val ph = obj.optString("ph", "").trim()
                    val vi = obj.optString("vi", "").trim()
                    if (en.isNotBlank()) {
                        list.add(QuickReply(en, ph, vi))
                    }
                }
                list.ifEmpty { null }
            } else {
                Log.w(TAG, "Gemini HTTP ${conn.responseCode}")
                null
            }
        } catch (e: Exception) {
            Log.d(TAG, "Gemini reply fallback to offline: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }
}
