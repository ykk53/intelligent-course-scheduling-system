package com.icss.backend.modules.agent.dto;

import java.util.List;

public class AgentProviderInfoVO {

    private String runtimeProtocol;
    private boolean chatChoicesSupported;
    public boolean isChatChoicesSupported(){return chatChoicesSupported;}
    public void setChatChoicesSupported(boolean value){chatChoicesSupported=value;}
    private boolean requestControlSupported;
    public String getRuntimeProtocol(){return runtimeProtocol;}
    public void setRuntimeProtocol(String value){runtimeProtocol=value;}
    public boolean isRequestControlSupported(){return requestControlSupported;}
    public void setRequestControlSupported(boolean value){requestControlSupported=value;}
    private boolean enabled;
    private String currentProvider;
    private List<String> availableProviders;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getCurrentProvider() {
        return currentProvider;
    }

    public void setCurrentProvider(String currentProvider) {
        this.currentProvider = currentProvider;
    }

    public List<String> getAvailableProviders() {
        return availableProviders;
    }

    public void setAvailableProviders(List<String> availableProviders) {
        this.availableProviders = availableProviders;
    }
}

