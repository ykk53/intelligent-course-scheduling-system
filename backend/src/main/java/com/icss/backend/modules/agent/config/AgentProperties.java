package com.icss.backend.modules.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private boolean enabled = true;
    private String provider = "mock";
    private int timeoutMs = 30000;
    private final OpenAi openai = new OpenAi();
    private final Zhipu zhipu = new Zhipu();
    private final Dify dify = new Dify();
    private final Langchain langchain = new Langchain();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public OpenAi getOpenai() {
        return openai;
    }

    public Zhipu getZhipu() {
        return zhipu;
    }

    public Dify getDify() {
        return dify;
    }

    public Langchain getLangchain() {
        return langchain;
    }

    public static class OpenAi {
        private String baseUrl = "https://api.openai.com";
        private String apiKey;
        private String model = "gpt-4.1-mini";

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }
    }

    public static class Zhipu {
        private String baseUrl = "https://open.bigmodel.cn/api/paas/v4";
        private String apiKey;
        private String model = "glm-4-flash";

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }
    }

    public static class Dify {
        private String baseUrl = "http://127.0.0.1";
        private String apiKey;
        private String responseMode = "blocking";
        private String user = "icss-user";
        private String appMode = "chat"; // chat | workflow
        private String queryInputKey = "text"; // used in workflow mode
        private boolean embedContext = false; // legacy mode: embed history/state into query

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getResponseMode() {
            return responseMode;
        }

        public void setResponseMode(String responseMode) {
            this.responseMode = responseMode;
        }

        public String getUser() {
            return user;
        }

        public void setUser(String user) {
            this.user = user;
        }

        public String getAppMode() {
            return appMode;
        }

        public void setAppMode(String appMode) {
            this.appMode = appMode;
        }

        public String getQueryInputKey() {
            return queryInputKey;
        }

        public void setQueryInputKey(String queryInputKey) {
            this.queryInputKey = queryInputKey;
        }

        public boolean isEmbedContext() {
            return embedContext;
        }

        public void setEmbedContext(boolean embedContext) {
            this.embedContext = embedContext;
        }
    }

    public static class Langchain {
        private String baseUrl = "http://127.0.0.1:8000";
        private String runtimeProtocol = "v2";
        private String serviceKey = "";
        private String runtimeBuild = "agent-v3-facts-20261031";

        public String getRuntimeProtocol() { return runtimeProtocol; }
        public void setRuntimeProtocol(String value) { runtimeProtocol = value; }
        public String getServiceKey() { return serviceKey; }
        public void setServiceKey(String value) { serviceKey = value; }
        public String getRuntimeBuild() { return runtimeBuild; }
        public void setRuntimeBuild(String value) { runtimeBuild = value; }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }
    }
}
