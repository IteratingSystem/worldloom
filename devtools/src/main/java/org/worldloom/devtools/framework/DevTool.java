package org.worldloom.devtools.framework;

import com.badlogic.gdx.scenes.scene2d.Actor;

/**
 * 一个开发工具页的描述。框架只认这个接口：按 {@link #category()} 分到顶层标签，按 {@link #title()} 作为子页标签。
 * 实现类不得依赖具体应用（路径、项目约定通过构造参数传入），以便整体搬进引擎。
 */
public interface DevTool {
    /**
     * 所属分类，同分类的工具排在同一个顶层标签下。
     *
     * @return 分类名
     */
    String category();

    /**
     * 页标题，显示在分类下的子标签上。
     *
     * @return 标题
     */
    String title();

    /**
     * 构建页面内容。仅在用户第一次切到该页时调用一次。
     *
     * @param context 框架提供的弹窗、提示等能力
     * @return 页面根控件
     */
    Actor createPage(DevToolContext context);
}
