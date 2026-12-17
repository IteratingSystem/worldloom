package org.worldloom.serialize.data;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.utils.Array;

/**
 * @Auther WenLong
 * @Date 2025/7/4 10:26
 * @Description 实体数据
 **/
public class EntityDatum {
    //在构造实体数据的过程中,可以通过地图对象和游戏世界两种方式构造,此属性记录构造数据的来源
    public int dataFrom;

    public int entityId;
    public int mapObjectId;
    //地图名称
    public String fromMap;
    /** 当前地图归属，与不可变的素材来源fromMap分离。 */
    public String mapId;
    /** 存档、联机和跨图引用使用的稳定实体身份。 */
    public String entityKey;
    public String name;
    public String type;
    public Array<CompMirror> compMirrors;
    public EntityDatum(){
    }

    // 轻量镜像只扫描一次。热点大镜像缓存位置，不保存组件引用或写入存档。
    private transient com.badlogic.gdx.utils.ObjectIntMap<String> positions;
    private transient int indexedSize, lookups;

    /** 可选查询不记录缺失日志。公开数组可被替换或重排，命中后校验，未命中仍扫描。 */
    public CompMirror findCompMirror(String name) {
        if (compMirrors == null || name == null) return null;
        int size = compMirrors.size;
        if (size >= 12 && (positions != null || ++lookups >= 8)) {
            if (positions == null) positions = new com.badlogic.gdx.utils.ObjectIntMap<>(size);
            if (indexedSize != size) {
                positions.clear();
                for (int i = size - 1; i >= 0; i--) positions.put(compMirrors.get(i).simpleName, i);
                indexedSize = size;
            }
            int slot = positions.get(name, -1);
            if (slot >= 0 && name.equals(compMirrors.get(slot).simpleName)) return compMirrors.get(slot);
        }
        for (int i = 0; i < size; i++) {
            CompMirror item = compMirrors.get(i);
            if (name.equals(item.simpleName)) {
                if (positions != null) positions.put(name, i);
                return item;
            }
        }
        return null;
    }

    /** 必需组件未找到时保留原日志。 */
    public CompMirror getCompMirror(String compName) {
        CompMirror result = findCompMirror(compName);
        if (result == null) Gdx.app.error(getTag(), "Missing component: " + compName);
        return result;
    }

    /** 兼容查询后直接向数组追加组件的旧调用。 */
    public boolean hasComp(String compName) {
        if (compMirrors == null) compMirrors = new Array<>();
        return findCompMirror(compName) != null;
    }

    /** 兼容旧的必需组件入口。 */
    public CompMirror getCompJson(String compName) { return getCompMirror(compName); }

    private String getTag(){
        return getClass().getSimpleName();
    }
    public boolean equals(EntityDatum entityDatum){
        return entityDatum.fromMap.equals(fromMap)  && entityDatum.mapObjectId == mapObjectId;
    }
}
