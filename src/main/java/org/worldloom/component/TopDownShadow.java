package org.worldloom.component;

import org.worldloom.component.parent.SerializeComponent;
import org.worldloom.serialize.SerializeParam;

/**
 * 标记实体参与俯视角阴影：既产生阴影，也接收其他实体的阴影。
 */
public class TopDownShadow extends SerializeComponent {
    /** 大于0时使用指定纵深，否则自动取纹理世界宽度的五分之一。 */
    @SerializeParam
    public float depth;

    /** 从绘制底边向上的脚点距离，单位为源像素。0 为底边，负值（默认 -1）沿用 ZIndex.offset。 */
    @SerializeParam
    public float footOffsetY = -1f;

    /** 只缩放显式设置的源像素偏移，原有排序偏移已经是缩放后的距离。 */
    public float resolveFootOffsetY(float sortingOffset, float scaleHeight) {
        return footOffsetY >= 0f && Float.isFinite(footOffsetY)
            ? footOffsetY * Math.abs(scaleHeight) : sortingOffset;
    }
}
