package org.worldloom.component;

import org.worldloom.component.parent.SerializeComponent;
import org.worldloom.serialize.SerializeParam;

/** 统一实体的地面脚点与渲染层级。额外排序偏移只改变遮挡顺序。 */
public class ZIndex extends SerializeComponent {
    /** 渲染层级，值越大越晚绘制。关闭跟随时使用此固定值，0 为普通层级。 */
    @SerializeParam
    public float index;

    /** 从绘制底边向上量取的源像素数。0 对齐底边，负值向下，随精灵纵向缩放。 */
    @SerializeParam
    public float footOffsetY;

    /** 仅用于跟随排序的地图像素偏移。0 使用脚点，正值靠后，负值靠前，不随纹理缩放。 */
    @SerializeParam
    public float sortOffsetY;

    /** 开启时按所属地图高度与排序位置更新层级，关闭时保留固定层级。 */
    @SerializeParam
    public boolean followY;

    /** 返回地图像素坐标中的地面脚点，不含腾空高度或排序修正。无绘制组件时按原尺寸计算。 */
    public float footY(Pos pos, Render render) {
        if (render == null) return pos.y + footOffsetY;
        return pos.y + render.offsetY + footOffsetY * Math.abs(render.scaleHeight);
    }

    /** 返回跟随排序使用的纵坐标，保留脚点供阴影、倒影和地面交互共用。 */
    public float sortY(Pos pos, Render render) {
        return footY(pos, render) + sortOffsetY;
    }
}
