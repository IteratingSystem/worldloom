package org.worldloom.component;

import com.badlogic.gdx.graphics.Color;
import org.worldloom.component.parent.SerializeComponent;
import org.worldloom.serialize.SerializeParam;

/** 世界空间的直线光束。仅绘制光路，可选用同实体的俯视角点光照亮落点。 */
public final class LightBeam extends SerializeComponent {
    /** 光束总开关。关闭时不绘制光束和起点光晕。 */
    @SerializeParam
    public boolean onOff = true;

    /** 跟随同实体的 TopDownPointLight 终点、开关和颜色。缺少点光时不显示。 */
    @SerializeParam
    public boolean linkPointLight = false;

    /** 起点和独立终点随精灵旋转。绑定点光后终点服从点光自己的旋转设置。 */
    @SerializeParam
    public boolean followRotation = true;

    /** 起点相对实体左下角的横向偏移，单位为源像素，向右为正。 */
    @SerializeParam
    public float startX = 0f;

    /** 起点相对实体左下角的纵向偏移，单位为源像素，向上为正。 */
    @SerializeParam
    public float startY = 0f;

    /** 独立终点相对实体左下角的横向偏移，单位为源像素，向右为正。 */
    @SerializeParam
    public float endX = 0f;

    /** 独立终点相对实体左下角的纵向偏移，单位为源像素，向上为正。 */
    @SerializeParam
    public float endY = -128f;

    /** 起点全宽，单位为源像素，零表示尖端。 */
    @SerializeParam
    public float startWidth = 6f;

    /** 中点全宽，单位为源像素，负值表示从起点到终点线性过渡。 */
    @SerializeParam
    public float middleWidth = -1f;

    /** 终点全宽，单位为源像素，零表示尖端。 */
    @SerializeParam
    public float endWidth = 64f;

    /** 发光端外圈光晕半径，单位为源像素，零表示不绘制光晕。 */
    @SerializeParam
    public float glowRadius = 0f;

    /** 独立模式光束颜色，透明度控制整体强度。 */
    @SerializeParam
    public Color color = new Color(Color.WHITE);

    /** 光束起点透明度，取值 0 到 1。 */
    @SerializeParam
    public float startAlpha = 0.32f;

    /** 末端淡出前的目标透明度，取值 0 到 1。 */
    @SerializeParam
    public float endAlpha = 0.11f;

    /** 靠近终点淡出到透明的长度占比，取值 0 到 1，零表示不淡出。 */
    @SerializeParam
    public float endFade = 0.2f;

    /** 应用俯视角点光的环境光衰减。关闭可保持恒定亮度。 */
    @SerializeParam
    public boolean useAmbient = true;
    /** 沿光路按起点、中点和终点计算全宽。进度从 0 到 1，负宽度端点按零处理。 */
    public float widthAt(float progress) {
        float start = Math.max(0f, startWidth);
        float end = Math.max(0f, endWidth);
        if (middleWidth < 0) return start + (end - start) * progress;
        return progress <= .5f
            ? start + (middleWidth - start) * (2f * progress)
            : middleWidth + (end - middleWidth) * (2f * progress - 1f);
    }
}
