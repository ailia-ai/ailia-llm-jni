package axip.ailia_llm

import java.io.Closeable

/**
 * Kotlin binding for ailia LLM library.
 * Provides Large Language Model inference capabilities.
 *
 * Calls JNI directly from Kotlin without going through Java wrappers.
 *
 * When using QNN, call [destroy] or [close] on the same thread that constructed this instance.
 * For QNN, release resources explicitly on that thread; do not rely on garbage collection.
 */
class AiliaLLM : Closeable {
    // Native pointer to AILIALLM instance
    private var nativeHandle: Long = 0

    // State tracking to prevent invalid API calls
    private var modelLoaded = false
    private var promptSet = false
    private var multimodalProjectorLoaded = false

    /** Detail of the last native error; valid until the next native operation. */
    fun getErrorDetail(): String = ailiaLLMGetErrorDetail(nativeHandle)

    init {
        val handleArray = LongArray(1)
        val status = ailiaLLMCreate(handleArray)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to create AiliaLLM instance. Status: $status")
        }
        nativeHandle = handleArray[0]
    }

    /**
     * Sets the CPU thread count before [openModelFile].
     * The default is 0 when this method is not called. On Android, automatic
     * selection uses performance (big/prime) cores, falling back to the existing
     * core-count heuristic when topology is unavailable.
     * Target decode/prefill, assistant and VLM/ALM CPU inference threads share this value.
     *
     * @param nThreads Thread count (0 selects automatically)
     * @throws IllegalArgumentException if nThreads is negative
     * @throws RuntimeException if the model is already open or the operation fails
     */
    fun setNumThreads(nThreads: Int) {
        require(nThreads >= 0) { "nThreads must be nonnegative" }
        val status = ailiaLLMSetNumThreads(nativeHandle, nThreads)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set thread count. Status: $status")
        }
    }

    /**
     * Sets the memory mode.
     *
     * Call this method before [openModelFile].
     * [AILIA_LLM_MEMORY_MODE_LOW] disables CPU weight repacking for the GGUF
     * target and MTP assistant. Speed and generated tokens may change.
     */
    fun setMemoryMode(mode: Int) {
        require(mode == AILIA_LLM_MEMORY_MODE_DEFAULT || mode == AILIA_LLM_MEMORY_MODE_LOW) {
            "Invalid memory mode: $mode"
        }
        val status = ailiaLLMSetMemoryMode(nativeHandle, mode)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set memory mode. Status: $status")
        }
    }

    /**
     * Configures QNN graph switching before [openModelFile]; disabled by default.
     * Applies to LLM, MTP, vision and audio graphs.
     * When disabled (default), contexts are retained to prioritize speed. The LLM context is
     * loaded with the MTP context when the MTP model is opened, or otherwise on the first
     * generation or before the first vision or audio input. When enabled, contexts are loaded when
     * needed and released when switching between media and the LLM to reduce memory usage,
     * but reloading may increase processing time. In both modes, vision and audio contexts
     * are loaded on first use. Enable this on devices with limited memory (e.g. VLM on SM8475).
     * Disabling succeeds even when QNN is unavailable. Enabling in that environment
     * throws with AILIA_LLM_STATUS_UNIMPLEMENTED.
     *
     * @param enable true to enable graph switching, false to disable (default: disabled)
     * @throws RuntimeException if the model is already open or the operation fails
     */
    fun setQNNGraphSwitching(enable: Boolean) {
        val status = ailiaLLMSetQNNGraphSwitching(nativeHandle, if (enable) 1 else 0)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set QNN graph switching. Status: $status")
        }
    }

    /** Selects a backend returned by [getBackendCount] and [getBackendName].
     * Must be called before [openModelFile]. HTP (QNN) accepts only .qnn;
     * explicitly selected CPU/GPU backends reject .qnn. Without a selection,
     * the model format determines the backend.
     */
    fun setBackend(index: Int) {
        val status = ailiaLLMSetBackend(nativeHandle, index)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set backend $index. Status: $status")
        }
    }

    /**
     * Opens a model file.
     *
     * @param path The path to a GGUF model or a self-contained QNN (.qnn) model package
     * @param nCtx The context length (0 for model default)
     * @throws RuntimeException if the operation fails
     */
    fun openModelFile(path: String, nCtx: Int) {
        val status = ailiaLLMOpenModelFileA(nativeHandle, path, nCtx)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to open model file: $path. Status: $status")
        }
        modelLoaded = true
        promptSet = false // Reset prompt state when loading a new model
    }


    /**
     * Open an MTP assistant and enable draft/target verification decoding.
     * Call once after [openModelFile] and before setting a prompt.
     * Supports text generation with CPU/GPU Gemma 4 GGUF and QNN models.
     * @param nDraft Number of draft tokens. Must be at least 1; QNN supports up to 3.
     * @param path Matching Gemma 4 assistant GGUF, or assistant .qnn for a QNN target
     * @throws RuntimeException if the model is not loaded or the operation fails
     */
    fun openMtpModel(path: String, nDraft: Int) {
        checkModelLoaded()
        require(nDraft > 0) { "nDraft must be positive" }
        val status = ailiaLLMOpenMtpModelFileA(nativeHandle, path, nDraft)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to open MTP model: $path. Status: $status")
        }
    }

    /**
     * Gets the context size of the model.
     *
     * @return The context size
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun getContextSize(): Int {
        checkModelLoaded()
        val size = IntArray(1)
        val status = ailiaLLMGetContextSize(nativeHandle, size)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get context size. Status: $status")
        }
        return size[0]
    }

    /**
     * Sets sampling parameters.
     *
     * @param topK The top-k sampling parameter (default: 40)
     * @param topP The top-p sampling parameter (default: 0.9)
     * @param temp The temperature parameter (default: 0.4)
     * @param seed The random seed (default: 1234)
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun setSamplingParams(topK: Int, topP: Float, temp: Float, seed: Int) {
        checkModelLoaded()
        val status = ailiaLLMSetSamplingParams(nativeHandle, topK, topP, temp, seed)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set sampling params. Status: $status")
        }
    }

    /**
     * Sets the repetition penalty for input and generated text starting with the next prompt.
     *
     * @param penalty Positive finite factor. Values above 1 discourage repetition. 1.0 disables it.
     * @param lastN Number of recent tokens to consider (default 64, 0 disables the penalty)
     * @throws IllegalArgumentException if penalty is nonpositive or nonfinite, or lastN is negative
     * @throws RuntimeException if the native operation fails
     */
    @JvmOverloads
    fun setRepetitionPenalty(penalty: Float, lastN: Int = 64) {
        require(penalty.isFinite() && penalty > 0f) { "penalty must be positive and finite" }
        require(lastN >= 0) { "lastN must be nonnegative" }
        val status = ailiaLLMSetRepetitionPenalty(nativeHandle, penalty, lastN)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set repetition penalty. Status: $status")
        }
    }

    /**
     * Enable or disable thinking (reasoning output).
     * Controls whether thinking models (e.g. Gemma4) output their reasoning process.
     * Must be called before setPrompt.
     *
     * @param enable true to enable thinking, false to disable (default: disabled)
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun setThinking(enable: Boolean) {
        val status = ailiaLLMSetThinking(nativeHandle, if (enable) 1 else 0)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set thinking. Status: $status")
        }
    }

    /**
     * Sets the prompt for generation.
     *
     * @param messages Array of chat messages
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun setPrompt(messages: Array<AiliaLLMChatMessage>) {
        val multimodalMessages = messages.map { msg ->
            AiliaLLMMultimodalChatMessage(msg.role, msg.content, null)
        }.toTypedArray()
        setPromptInternal(multimodalMessages)
    }

    /**
     * Sets the prompt for generation with multimodal support.
     * Automatically detects whether to use text-only or multimodal processing
     * based on the presence of media data.
     *
     * @param messages Array of multimodal chat messages
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun setPrompt(messages: Array<AiliaLLMMultimodalChatMessage>) {
        setPromptInternal(messages)
    }

    /**
     * Internal implementation for setting prompts.
     * Automatically routes to text-only or multimodal processing based on media data presence.
     */
    private fun setPromptInternal(messages: Array<AiliaLLMMultimodalChatMessage>) {
        checkModelLoaded()
        val hasMediaData = messages.any { it.mediaData?.isNotEmpty() == true }

        if (hasMediaData) {
            checkMultimodalProjectorLoaded()
            val status = ailiaLLMSetMultimodalPrompt(nativeHandle, messages, messages.size)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to set multimodal prompt. Status: $status")
            }
        } else {
            val textMessages = messages.map { AiliaLLMChatMessage(it.role, it.content) }.toTypedArray()
            val status = ailiaLLMSetPrompt(nativeHandle, textMessages, textMessages.size)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to set prompt. Status: $status")
            }
        }
        promptSet = true
    }

    /**
     * Sets the tool (function) definitions for tool use (function calling).
     * The tools are rendered into the prompt through the chat template on the next
     * setPromptJson call, the output is constrained to the tool call syntax, and the
     * buffered output can be retrieved with getResponseJson().
     *
     * While tools are set, setPrompt fails with INVALID_STATE. Use setPromptJson
     * from the first turn and retrieve the assistant with getResponseJson().
     * Delta text remains available for optional streaming previews.
     *
     * Available for models whose chat template supports tool calling (e.g. Gemma 4).
     *
     * @param toolsJson OpenAI-compatible JSON array of tool definitions, e.g.
     *   [{"type":"function","function":{"name":"get_weather","description":"...","parameters":{...}}}]
     *   Pass null or an empty string to clear the tools.
     * @throws RuntimeException if the JSON is invalid or the operation fails
     */
    fun setTools(toolsJson: String?) {
        val status = ailiaLLMSetTools(nativeHandle, toolsJson)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to set tools. Status: $status")
        }
    }

    /** Sets structured history; required with tools. User content arrays accept
     * text and image or audio parts with file_path or base64 data. Load a
     * matching projector for media. Submit image and audio in separate prompts.
     */
    fun setPromptJson(messagesJson: String) {
        checkModelLoaded()
        val status = ailiaLLMSetPromptJson(nativeHandle, messagesJson.toByteArray(Charsets.UTF_8))
        if (status != AILIA_LLM_STATUS_SUCCESS) throw RuntimeException("SetPromptJson failed: $status")
        promptSet = true
    }

    /** Gets buffered assistant JSON. Deltas need not be accumulated by the caller. */
    fun getResponseJson(): String {
        checkPromptSet()
        val size = IntArray(1)
        var status = ailiaLLMGetResponseJsonSize(nativeHandle, size)
        if (status != AILIA_LLM_STATUS_SUCCESS) throw RuntimeException("GetResponseJsonSize failed: $status")
        val buffer = ByteArray(size[0])
        status = ailiaLLMGetResponseJson(nativeHandle, buffer, size[0])
        if (status != AILIA_LLM_STATUS_SUCCESS) throw RuntimeException("GetResponseJson failed: $status")
        return String(buffer, 0, size[0] - 1, Charsets.UTF_8)
    }

    /**
     * Generates one token.
     *
     * @return true if generation is done, false otherwise. On completion, getDeltaText() returns an empty string.
     * @throws RuntimeException if the operation fails or prompt not set
     */
    fun generate(): Boolean {
        checkPromptSet()
        val done = IntArray(1)
        val status = ailiaLLMGenerate(nativeHandle, done)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to generate. Status: $status")
        }
        return done[0] != 0
    }

    /**
     * Gets the generated text (delta).
     *
     * @return The generated text
     * @throws RuntimeException if the operation fails
     */
    fun getDeltaText(): String {
        val size = IntArray(1)
        var status = ailiaLLMGetDeltaTextSize(nativeHandle, size)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get delta text size. Status: $status")
        }

        val buffer = ByteArray(size[0])
        status = ailiaLLMGetDeltaText(nativeHandle, buffer, size[0])
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get delta text. Status: $status")
        }

        // Convert byte array to string (UTF-8), excluding null terminator
        return String(buffer, 0, size[0] - 1, Charsets.UTF_8)
    }

    /**
     * Gets the token count for a text.
     *
     * @param text The text to tokenize
     * @return The number of tokens
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun getTokenCount(text: String): Int {
        checkModelLoaded()
        val count = IntArray(1)
        val status = ailiaLLMGetTokenCount(nativeHandle, count, text)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get token count. Status: $status")
        }
        return count[0]
    }

    /**
     * Gets the prompt token count.
     *
     * @return The number of prompt tokens
     * @throws RuntimeException if the operation fails or prompt not set
     */
    fun getPromptTokenCount(): Int {
        checkPromptSet()
        val count = IntArray(1)
        val status = ailiaLLMGetPromptTokenCount(nativeHandle, count)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get prompt token count. Status: $status")
        }
        return count[0]
    }

    /**
     * Opens a multimodal projector file for vision/audio support.
     * Must be called after openModelFile() to enable multimodal capabilities.
     *
     * @param path The path to a GGUF projector or a QNN (-mmproj.qnn) encoder package
     * @throws RuntimeException if the operation fails or model not loaded
     */
    fun openMultimodalProjectorFile(path: String) {
        checkModelLoaded()
        val status = ailiaLLMOpenMultimodalProjectorFileA(nativeHandle, path)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to open multimodal projector file: $path. Status: $status")
        }
        multimodalProjectorLoaded = true
    }

    /**
     * Gets the multimodal capabilities of the loaded model.
     *
     * @return AiliaLLMMultimodalCapabilities object with vision and audio support flags
     * @throws RuntimeException if the operation fails or projector not loaded
     */
    fun getMultimodalCapabilities(): AiliaLLMMultimodalCapabilities {
        checkMultimodalProjectorLoaded()
        val visionSupport = IntArray(1)
        val audioSupport = IntArray(1)
        val status = ailiaLLMGetMultimodalCapabilities(nativeHandle, visionSupport, audioSupport)
        if (status != AILIA_LLM_STATUS_SUCCESS) {
            throw RuntimeException("Failed to get multimodal capabilities. Status: $status")
        }
        return AiliaLLMMultimodalCapabilities(
            visionSupport = visionSupport[0] != 0,
            audioSupport = audioSupport[0] != 0
        )
    }

    /**
     * Destroys the AiliaLLM instance and releases resources.
     *
     * When using QNN, this method must be called on the same thread that constructed this instance.
     * When using QNN, moving only resource release to another thread, such as the
     * UI thread, may cause `QnnDevice_create failed: code 14001` when QNN is
     * subsequently used on a different thread.
     */
    fun destroy() {
        if (nativeHandle != 0L) {
            ailiaLLMDestroy(nativeHandle)
            nativeHandle = 0
            modelLoaded = false
            promptSet = false
            multimodalProjectorLoaded = false
        }
    }

    /**
     * Implements Closeable for use with use { } blocks.
     * When using QNN, this method must be called on the same thread that constructed this instance, as with [destroy].
     */
    override fun close() {
        destroy()
    }

    /**
     * Attempts to release native resources when the object is garbage collected.
     * Finalization does not guarantee execution on the thread that constructed this instance.
     * When using QNN, call [destroy] or [close] explicitly on that thread before garbage collection.
     */
    @Suppress("deprecation")
    protected fun finalize() {
        destroy()
    }

    private fun checkModelLoaded() {
        if (!modelLoaded) {
            throw RuntimeException("Model not loaded. Call openModelFile() first.")
        }
    }

    private fun checkPromptSet() {
        if (!promptSet) {
            throw RuntimeException("Prompt not set. Call setPrompt() first.")
        }
    }

    private fun checkMultimodalProjectorLoaded() {
        if (!multimodalProjectorLoaded) {
            throw RuntimeException("Multimodal projector not loaded. Call openMultimodalProjectorFile() first.")
        }
    }

    companion object {
        const val AILIA_LLM_MEMORY_MODE_DEFAULT = 0
        const val AILIA_LLM_MEMORY_MODE_LOW = 1

        // Status codes
        const val AILIA_LLM_STATUS_SUCCESS = 0
        const val AILIA_LLM_STATUS_INVALID_ARGUMENT = -1
        const val AILIA_LLM_STATUS_ERROR_FILE_API = -2
        const val AILIA_LLM_STATUS_INVALID_VERSION = -3
        const val AILIA_LLM_STATUS_BROKEN = -4
        const val AILIA_LLM_STATUS_MEMORY_INSUFFICIENT = -5
        const val AILIA_LLM_STATUS_THREAD_ERROR = -6
        const val AILIA_LLM_STATUS_INVALID_STATE = -7
        const val AILIA_LLM_STATUS_CONTEXT_FULL = -8
        const val AILIA_LLM_STATUS_ERROR_BUFFER_API = -9
        const val AILIA_LLM_STATUS_PARSE_ERROR = -10
        const val AILIA_LLM_STATUS_UNIMPLEMENTED = -15
        const val AILIA_LLM_STATUS_OTHER_ERROR = -128

        init {
            try {
                // JNI bindings are integrated into the main ailia_llm library
                System.loadLibrary("ailia_llm")

                // Test that JNI is working
                val result = testJNI()
                System.err.println("JNI test result: $result")
            } catch (e: UnsatisfiedLinkError) {
                System.err.println("Failed to load ailia_llm library: ${e.message}")
                throw e
            }
        }

        /**
         * Gets the number of available backends (GPU, CPU, HTP (QNN)).
         * HTP appears only when a compatible QNN runtime is available.
         *
         * @return The number of backends
         * @throws RuntimeException if the operation fails
         */
        @JvmStatic
        fun getBackendCount(): Int {
            val count = IntArray(1)
            val status = ailiaLLMGetBackendCount(count)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to get backend count. Status: $status")
            }
            return count[0]
        }

        /**
         * Gets the name of a backend by index.
         *
         * @param index The backend index
         * @return The backend name
         * @throws RuntimeException if the operation fails
         */
        @JvmStatic
        fun getBackendName(index: Int): String {
            val name = arrayOfNulls<String>(1)
            val status = ailiaLLMGetBackendName(name, index)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to get backend name. Status: $status")
            }
            return name[0] ?: throw RuntimeException("Backend name is null")
        }

        /**
         * Gets the canonical QNN model name for this device, such as "sm8475".
         * The compiler emits `<name>.qnn` and `<name>-mmproj.qnn`.
         * Distributed filenames may include a model prefix; select matching
         * text and projector packages for the same SoC and model.
         * When the QNN runtime libraries are bundled in the APK's native library
         * directory, no QNN or ADSP library-path environment variable is required.
         */
        @JvmStatic
        fun getQNNModelName(): String {
            val modelName = arrayOfNulls<String>(1)
            val status = ailiaLLMGetQNNModelName(modelName)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to get QNN model name. Status: $status")
            }
            return modelName[0] ?: throw RuntimeException("QNN model name is null")
        }

        /** Gets the NPU model identifier, such as "sm8475" or "mt6991", without opening a model. */
        @JvmStatic
        fun getModelName(): String {
            val modelName = arrayOfNulls<String>(1)
            val status = ailiaLLMGetModelName(modelName)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to get model name. Status: $status")
            }
            return modelName[0] ?: throw RuntimeException("Model name is null")
        }

        @JvmStatic
        fun getBackendDeviceName(index: Int): String {
            val name = arrayOfNulls<String>(1)
            val status = ailiaLLMGetBackendDeviceName(name, index)
            if (status != AILIA_LLM_STATUS_SUCCESS) {
                throw RuntimeException("Failed to get backend device name. Status: $status")
            }
            return name[0] ?: throw RuntimeException("Backend device name is null")
        }

        // Native methods - called directly from Kotlin
        @JvmStatic
        private external fun testJNI(): Int

        @JvmStatic
        private external fun ailiaLLMGetBackendCount(count: IntArray): Int

        @JvmStatic
        private external fun ailiaLLMGetBackendName(name: Array<String?>, index: Int): Int

        @JvmStatic
        private external fun ailiaLLMGetQNNModelName(modelName: Array<String?>): Int
        @JvmStatic
        private external fun ailiaLLMGetModelName(modelName: Array<String?>): Int
        @JvmStatic
        private external fun ailiaLLMGetBackendDeviceName(name: Array<String?>, index: Int): Int

        @JvmStatic
        private external fun ailiaLLMCreate(handle: LongArray): Int
    }

    // Instance native methods
    private external fun ailiaLLMSetNumThreads(handle: Long, nThreads: Int): Int
    private external fun ailiaLLMSetMemoryMode(handle: Long, mode: Int): Int
    private external fun ailiaLLMSetQNNGraphSwitching(handle: Long, enabled: Int): Int
    private external fun ailiaLLMSetBackend(handle: Long, index: Int): Int
    private external fun ailiaLLMOpenModelFileA(handle: Long, path: String, nCtx: Int): Int
    private external fun ailiaLLMOpenMtpModelFileA(handle: Long, path: String, nDraft: Int): Int
    private external fun ailiaLLMGetErrorDetail(handle: Long): String
    private external fun ailiaLLMGetContextSize(handle: Long, size: IntArray): Int
    private external fun ailiaLLMSetSamplingParams(handle: Long, topK: Int, topP: Float, temp: Float, seed: Int): Int
    private external fun ailiaLLMSetRepetitionPenalty(handle: Long, penalty: Float, lastN: Int): Int
    private external fun ailiaLLMSetThinking(handle: Long, enable: Int): Int
    private external fun ailiaLLMSetPromptJson(handle: Long, messagesJson: ByteArray): Int
    private external fun ailiaLLMGetResponseJsonSize(handle: Long, size: IntArray): Int
    private external fun ailiaLLMGetResponseJson(handle: Long, buffer: ByteArray, size: Int): Int
    private external fun ailiaLLMSetPrompt(handle: Long, messages: Array<AiliaLLMChatMessage>, messageCount: Int): Int
    private external fun ailiaLLMSetTools(handle: Long, toolsJson: String?): Int
    private external fun ailiaLLMGenerate(handle: Long, done: IntArray): Int
    private external fun ailiaLLMGetDeltaTextSize(handle: Long, size: IntArray): Int
    private external fun ailiaLLMGetDeltaText(handle: Long, buffer: ByteArray, bufSize: Int): Int
    private external fun ailiaLLMGetTokenCount(handle: Long, count: IntArray, text: String): Int
    private external fun ailiaLLMGetPromptTokenCount(handle: Long, count: IntArray): Int
    private external fun ailiaLLMDestroy(handle: Long)
    private external fun ailiaLLMOpenMultimodalProjectorFileA(handle: Long, path: String): Int
    private external fun ailiaLLMGetMultimodalCapabilities(handle: Long, visionSupport: IntArray, audioSupport: IntArray): Int
    private external fun ailiaLLMSetMultimodalPrompt(handle: Long, messages: Array<AiliaLLMMultimodalChatMessage>, messageCount: Int): Int
}
