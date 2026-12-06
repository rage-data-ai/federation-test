package com.cmcc.cmdevops.security.federation.ask;

/**
 * 问数过程事件（run / align / tbox / agent / sql / answer / clarify / error）。
 */
@FunctionalInterface
public interface AskListener {

    void emit(String event, Object data);
}
