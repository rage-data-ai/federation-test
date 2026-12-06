package com.cmcc.cmdevops.security.federation.ask;

/** 对话一轮（user / assistant）。 */
public record Turn(String role, String content) {
}
