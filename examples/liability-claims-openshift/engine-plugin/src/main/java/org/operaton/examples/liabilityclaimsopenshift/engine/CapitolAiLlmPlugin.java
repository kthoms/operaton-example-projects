package org.operaton.examples.liabilityclaimsopenshift.engine;

import io.github.kthoms.operaton.connector.aillm.AiLlmPlugin;
import io.github.kthoms.operaton.connector.aillm.LlmModelConfig;
import java.time.Duration;
import java.util.Map;

/**
 * AI LLM engine plugin of the Capitol claims example. Registers the model {@code default}, an
 * OpenAI-compatible endpoint (Ollama on the host) configured from the environment:
 * {@code OLLAMA_BASE_URL} and {@code LLM_TEXT_MODEL}. Registered in the engine's plugin list in
 * {@code standalone.xml} ({@code engine/configure.cli}) and instantiated through the public no-arg constructor.
 */
public class CapitolAiLlmPlugin extends AiLlmPlugin {

    static final String DEFAULT_BASE_URL = "http://host.crc.testing:11434/v1";
    static final String DEFAULT_TEXT_MODEL = "qwen2.5:3b";

    public CapitolAiLlmPlugin() {
        this(System.getenv());
    }

    CapitolAiLlmPlugin(Map<String, String> env) {
        LlmModelConfig model = new LlmModelConfig();
        model.setProvider("openai");
        model.setBaseUrl(valueOrDefault(env, "OLLAMA_BASE_URL", DEFAULT_BASE_URL));
        model.setModel(valueOrDefault(env, "LLM_TEXT_MODEL", DEFAULT_TEXT_MODEL));
        model.setTemperature(0.0);
        model.setTimeout(Duration.ofSeconds(120));
        // Ollama runs inside the cluster network / on the host and speaks plain http.
        model.setAllowInsecureHttp(true);
        addModel(DEFAULT_MODEL_NAME, model);
    }

    private static String valueOrDefault(Map<String, String> env, String key, String fallback) {
        String value = env.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
