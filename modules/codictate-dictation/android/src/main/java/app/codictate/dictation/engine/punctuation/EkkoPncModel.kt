package app.codictate.dictation.engine.punctuation

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.LongBuffer

/**
 * The real Punctuation Model: ekko-pnc's weights from a local folder, opened the way the
 * Python reference (`ekko-stt[pnc]==0.1.2`, `Punctuator.__init__`) opens them. Port of
 * `targets/codictateapp/EkkoPncModel.swift` and `EkkoPncBridge.mm` (desktop
 * `ekko-pnc-model.ts`).
 *
 * - `pnc.int8.onnx` in one ONNX Runtime session on the CPU execution provider: default
 *   session options with no provider appended, as Python's
 *   `InferenceSession(path, providers=["CPUExecutionProvider"])`. ONNX Runtime comes from
 *   its Java API in Microsoft's AAR (ADR-0006), so there is no JNI of ours.
 * - `tokenizer.json` in [EkkoPncTokenizer]. Python reads nothing else for the tokenizer, so
 *   neither does this (`tokenizer_config.json` is not read).
 * - `config.json`'s `id2label` as the label table.
 *
 * ONNX Runtime's Android build carries 1DS telemetry. Codictate promises no analytics, so
 * the AAR's manifest (whose `TelemetryInitializer` provider starts it) is never merged
 * (`build.gradle`), `ORT_DISABLE_TELEMETRY=1` is set before the process's one
 * [OrtEnvironment] is created, and telemetry events are disabled on it as well.
 */
internal class EkkoPncModel(directory: String) : PunctuationModel {

    override val labels: Map<Int, String>
    private val tokenizer: EkkoPncTokenizer
    private val session: OrtSession
    private val outputName: String

    init {
        val folder = File(directory)
        val tokenizerJson = read(File(folder, TOKENIZER_FILE))
        labels = labelTable(read(File(folder, CONFIG_FILE)), directory)
        tokenizer = EkkoPncTokenizer(tokenizerJson)
        val modelPath = File(folder, MODEL_FILE).path
        try {
            // Default options: the CPU provider, ONNX Runtime's default threads and graph
            // optimizations, as on iOS.
            session = OrtSession.SessionOptions().use { options -> environment().createSession(modelPath, options) }
            outputName = session.outputNames.firstOrNull()
                ?: throw PunctuationException("the model has no outputs")
        } catch (error: PunctuationException) {
            throw PunctuationException("could not load PnC model $modelPath: ${error.message}")
        } catch (error: Exception) {
            throw PunctuationException("could not load PnC model $modelPath: ${error.message}")
        }
    }

    override fun encode(words: List<String>): PretokenizedEncoding = tokenizer.encode(words)

    override fun run(inputIds: LongArray): PunctuationLogits {
        try {
            val environment = environment()
            val shape = longArrayOf(1, inputIds.size.toLong())
            val mask = LongArray(inputIds.size) { 1L }
            OnnxTensor.createTensor(environment, LongBuffer.wrap(inputIds), shape).use { ids ->
                OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape).use { attention ->
                    session.run(mapOf("input_ids" to ids, "attention_mask" to attention), setOf(outputName)).use { result ->
                        val output = result.get(0) as? OnnxTensor
                            ?: throw PunctuationException("the model gave no output tensor")
                        if (output.info.type != OnnxJavaType.FLOAT) {
                            throw PunctuationException("the model gave logits that are not float32")
                        }
                        val buffer = output.floatBuffer
                        val data = FloatArray(buffer.remaining())
                        buffer.get(data)
                        return PunctuationLogits(data, output.info.shape)
                    }
                }
            }
        } catch (error: PunctuationException) {
            throw PunctuationException("PnC inference failed: ${error.message}")
        } catch (error: Exception) {
            throw PunctuationException("PnC inference failed: ${error.message}")
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        /** `Punctuator(model_filename="pnc.int8.onnx")`. */
        const val MODEL_FILE = "pnc.int8.onnx"
        const val TOKENIZER_FILE = "tokenizer.json"
        const val CONFIG_FILE = "config.json"

        private val environmentLock = Any()
        @Volatile private var sharedEnvironment: OrtEnvironment? = null

        /** The process's one [OrtEnvironment], created on first use with telemetry off. */
        private fun environment(): OrtEnvironment {
            sharedEnvironment?.let { return it }
            synchronized(environmentLock) {
                sharedEnvironment?.let { return it }
                disableTelemetryInEnvironment()
                val environment = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING, "codictate-pnc")
                environment.setTelemetry(false)
                sharedEnvironment = environment
                return environment
            }
        }

        /**
         * Read with getenv when ONNX Runtime starts its telemetry; must come first. Through
         * `android.system.Os` by reflection, so the class also runs on a desktop JVM (the
         * parity check), where ONNX Runtime has no telemetry.
         */
        private fun disableTelemetryInEnvironment() {
            try {
                Class.forName("android.system.Os")
                    .getMethod("setenv", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(null, "ORT_DISABLE_TELEMETRY", "1", true)
            } catch (_: ClassNotFoundException) {
            }
        }

        /** `{int(key): value for key, value in config["id2label"].items()}`. */
        private fun labelTable(json: String, directory: String): Map<Int, String> {
            val id2label = try {
                JSONObject(json).opt("id2label") as? JSONObject
            } catch (error: org.json.JSONException) {
                null
            } ?: throw PunctuationException("invalid PnC config in $directory: no id2label")
            val labels = HashMap<Int, String>()
            val keys = id2label.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = id2label.opt(key)
                val id = if (key.isNotEmpty() && key.all { it in '0'..'9' }) key.toIntOrNull() else null
                if (id == null || value !is String) {
                    throw PunctuationException("invalid PnC config in $directory: id2label $key: $value")
                }
                labels[id] = value
            }
            return labels
        }

        private fun read(file: File): String = try {
            file.readText(Charsets.UTF_8)
        } catch (error: IOException) {
            throw PunctuationException("could not read ${file.path}: ${error.message}")
        }
    }
}
