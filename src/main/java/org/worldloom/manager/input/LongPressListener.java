package org.worldloom.manager.input;

public interface LongPressListener {
    /** 仅接收关心的物理键，默认保留原有的全键监听。 */
    default boolean acceptsKey(int keycode) { return true; }

    /** 只需要松键短按的监听可返回 false，不触发到时长按回调。 */
    default boolean needsLongPress() { return true; }

    void onLongPress(int keycode);
    void onShortPress(int keycode);
}
