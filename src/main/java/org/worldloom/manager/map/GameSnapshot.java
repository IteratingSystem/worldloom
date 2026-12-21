package org.worldloom.manager.map;

import com.badlogic.gdx.utils.ObjectMap;
import org.worldloom.serialize.data.EntityData;
import org.worldloom.serialize.data.Properties;

public class GameSnapshot {
    public int saveFormatVersion = 1;
    public String curtMap;
    public ObjectMap<String, EntityData> entityData;
    public ObjectMap<String, Properties> systemProps;  // 改为使用类名作为key
    /** 独立编码器不与游戏线程共享 Json 状态，仅对 captureSave 返回的快照异步调用。 */
    public String encode() { return new com.badlogic.gdx.utils.Json().toJson(this); }

    public GameSnapshot(){
        entityData = new ObjectMap<>();
        systemProps = new ObjectMap<>();
    }
}
