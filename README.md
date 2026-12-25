# Worldloom

Worldloom 是基于 LibGDX、Artemis-ODB 和 Tiled 的嵌入式 2D ECS 游戏引擎。它负责建立并驱动 Artemis `World`，把 Tiled 对象转换为实体，并提供地图切换、存档、渲染、Box2D、输入、交互、状态机、行为树、Scene2D UI、光影和音频等通用能力。

Worldloom 不接管 LibGDX 的 `ApplicationListener` 或 `Screen`。游戏项目仍然拥有平台启动、页面和业务内容；引擎通过 `WorldloomEngine` 统一管理 ECS World 的创建、系统顺序、每帧更新、窗口变化和释放。

构建器在 Artemis World 完整初始化后才加载实体。4.13.5起，注入、系统初始化或实体加载失败都会尝试释放世界，再重新抛出原始异常；清理异常作为 suppressed 保留。物理世界延迟至系统initialize创建，系统安装失败不会预占Box2D资源。宿主只持有成功返回的engine。dispose进入时立即关闭引擎入口，即使某个系统清理失败，后续update和重复dispose也不会再次访问或释放原生资源；各系统仍须支持未完成初始化时的清理。

当前源码版本以`gradle.properties`中的`worldloomVersion`为准。版本号的选择与发布步骤见 [VERSIONING.md](VERSIONING.md)。

4.28.7 的俯视角点光只在逐灯合成期间激活底层灯。业务开关使用组件的 `onOff`，切勿读取底层 `light.isActive()` 推断营业或昼夜状态。熄灭或位于后台地图的灯会跳过位置旋转计算。

## 1. 环境与依赖

- JDK 21
- Gradle 8.14.5（项目当前使用版本）
- LibGDX 1.14.2
- Artemis-ODB 2.3.0
- Tiled 1.11.x 至 1.12.x
- 使用 gdx-liftoff 风格的资源模块，并生成 `assets.txt`

通过 JitPack 引入：

```gradle
repositories {
    maven { url 'https://jitpack.io' }
}

dependencies {
    api "com.github.IteratingSystem:worldloom:4.8.0"
}
```

Worldloom 还集成了 box2dlights、gdx-ai、blade-ink、Artemis contrib event bus、extended component mapper 和 profiler 等依赖。

## 2. 总体架构

```text
[Tiled .tmx / propertytypes.json]
                |
                v
[AssetManager] -> [MapManager] -> [GameSnapshotManager] -> [EntityFactory]
                                                                    |
[WorldloomEngine] --------------------------------------------------+-> [Artemis World]
                                                                          |
                                                                          +-> [Box2D / Light]
                                                                          +-> [地图 / 实体 / UI 渲染]
                                                                          +-> [输入 / 交互 / AI / 状态机]
                                                                          +-> [多地图存档]
```

主要职责如下：

| 模块 | 职责 |
| --- | --- |
| `AssetManager` | 根据 `assets.txt` 批量加载地图、纹理、行为树、Ink、噪声纹理和音频 |
| `MapManager` | 解析全部地图的实体层与物理层，保存不可变的初始实体数据 |
| `GameSnapshotManager` | 管理一次游戏会话的当前地图、各地图实体快照和系统属性 |
| `EntityBuilder` / `EntitySerializer` | 在 Tiled 数据、存档数据和运行时实体之间转换 |
| `WorldloomEngine` | 创建并持有 Artemis `World`，统一驱动生命周期 |
| `WorldloomGameModule` | 把游戏业务系统注册到稳定的执行阶段 |
| `EventSystem` | 在游戏代码与引擎系统之间传递实体、地图、相机、UI 等命令 |

组件名称绑定复用`ReflectionManager.getSubTypesBySimpleName(Component.class)`的只读索引；同名组件会在加载时明确报错，避免按遍历顺序绑定到错误类型。地图转换及恢复只查询实际挂载组件，并按缓存的类型顺序排序，保留原资源恢复顺序；更换宿主根类会清理名称和顺序缓存。

Tiled类默认值按`propertytype`声明类型查索引，未声明时回退到属性名；未知或重复类型立即报错。实体恢复遇到未知组件、非序列化字段、非法枚举或数组转换失败时抛出包含地图/实体/字段位置的异常，并回滚本批创建的全部实体，不保留默认值掩盖错误。Tiled中已删除的组件字段也应一并清理；普通对象元数据仍可保留在组件之外。

## 3. 最小接入流程

初始化顺序是引擎契约的一部分：先配置 Worldloom，再加载资源并初始化地图，随后选择新游戏或存档会话，最后创建 `WorldloomEngine`。

### 3.1 创建应用配置

在创建任何 `UIStage` 或加载引擎资源前完成配置：

```java
WorldloomConfig config = WorldloomConfig.builder()
    .ui(640, 360, 1f)
    .game(640, 360)
    .cameraZoom(1f)
    .pixelPerfectCamera(PixelPerfectCameraConfig.enabled())
    .worldScale(1f / 16f)
    .gravity(0f, -9.8f)
    .allowPhysicsSleep(false)
    .combineTileShapes(true)
    .legacyBox2dLights(false)
    .initialMap("island")
    .skin("skin/main.json")
    .tiledPropertyTypes("propertytypes.json")
    .entityLayer("island", "entities")
    .physicsLayers("island", "ground", "wall")
    .hiddenLayers("island", "WATER")
    .build();

Worldloom.configure(config);
```

`WorldloomConfig` 构建后不可修改。相机缩放等运行时状态应通过 `CameraEvent` 修改，不要把运行状态写回配置。

### 3.2 注册反射根包

Worldloom 通过类的简单名称寻找游戏项目中的状态、输入处理器、交互监听器、碰撞监听器和 Shader uniform 类：

```java
Worldloom.setGameRootClass(MainGame.class);
```

传入游戏项目根包内的类。未调用时，引擎只能扫描自己的包，游戏侧扩展类将无法实例化。

### 3.3 加载资源

这里使用的是 `org.worldloom.manager.AssetManager`，不是直接使用 LibGDX 同名类：

```java
AssetManager assets = AssetManager.getInstance();
assets.loadAssets();

// 在加载页面每帧调用
assets.update();
float progress = assets.getProgress();
```

4.18.0起，无需业务页面调用`setLoaders`。4.19.1起，在底层资源容器的`getLoader(type, fileName)`查询入口按类型补齐TMX、行为树和Ink加载器，直接加载与依赖加载使用同一规则；已有加载器（包括后缀专用加载器）优先，不会被自动注册覆盖。读取皮肤、图片或仅获取`getGdxAssetManager()`不会初始化地图加载器；首次请求TiledMap加载器时才从`WorldloomConfig.tiledPropertyTypes(path)`取路径并读取类型文件。路径默认`propertytypes.json`，例如Island为`tiled/propertytypes.json`。缺文件/坏类型仍明确报错，不回退到普通TMX加载器。直接创建原生LibGDX AssetManager不属于此自动接入入口。

旧`setLoaders(path)`已弃用，仅为兼容设置类型路径；同路径重复调用无副作用，不会覆盖任何业务加载器，默认地图加载器创建后禁止更换来源。业务仍可通过`setLoader(type, customLoader)`显式覆盖。底层容器是借用对象，统一由引擎AssetManager释放：dispose幂等清理Skin/Bundle借用缓存并脱离单例；旧句柄后续操作报错，下次getInstance创建独立容器。旧实例重复dispose不会释放新容器。

4.19.0起，默认值解析、嵌套类递归及标量转换交给LibGDX原生逻辑，类型索引在加载器内只初始化一次。`propertytypes.json`仍是默认值的数据来源：`TiledPropertySource`只在内存中把独立数组包装为原生需要的`propertyTypes`项目结构，不写文件，不另维护默认值副本；路径也可直接指向已有`.tiled-project`。文件读取边界只索引类型/成员名称并校验唯一性来补空类及保留未知字段。旧`Member`、`PropertyType`已弃用，仅留外部源码兼容，运行加载及内部类型检查不再依赖旧转换器。

4.19.1补齐原生的嵌套局部合并边界：如Child.power默认3、Parent.child.power默认9，地图仅覆盖child.enabled时，power仍为9。适配器临时叠加当前上下文默认值，再交原生转换；XML覆盖及JSON多层默认都保留未修改的字段，数组/标量整体替换。每次调用后恢复缓存定义，不让兄弟实例互相影响，不为此增加业务组件的复杂字段。

4.19.2修复无加载参数时的类型初始化：`loadAsset(path, TiledMap.class)`与底层`load(path, TiledMap.class)`无需手动构造`TmxMapLoader.Parameters`，进入地图解析前即确保默认类型索引就绪。同步加载、异步资源队列、空参数与显式参数沿用同一个入口，不改变原生坐标转换及flipY设置；同一加载器复用多张地图仍只建立一次索引。

`EcsMapLoader`仍保留空标记类、严格组件字段契约、胶囊及旧XML list扩展：原生1.14.2会跳过空类、丢弃类内未知字段并添加`type`元数据。适配器补回空类，移除元信息后让原生恢复真实同名type字段；未知属性原值留到组件映射边界报错。覆盖值查找限定当前类的直接成员，修正原生递归查找把子类同名值套到父类的问题；颜色等可变默认值由原生为每份配置独立创建。业务组件字段仍遵循标量/枚举契约。

当 `progress >= 1f` 后初始化地图数据：

```java
Worldloom.initializeMaps();
```

地图初始化在一个应用进程中只执行一次。不要在每次进入游戏页面时重复调用。

### 3.4 建立新游戏或读取存档

新游戏：

```java
Worldloom.startNewGame();
```

读取已有 JSON 存档：

```java
Worldloom.loadGame(saveJson);
```

二者必须在 `engineBuilder().build()` 之前完成，因为地图系统和存档恢复系统在创建 Artemis World 时就需要当前会话。

### 3.5 注册游戏系统并驱动引擎

```java
public final class GameModule implements WorldloomGameModule {
    @Override
    public void registerSystems(WorldloomSystemRegistry systems) {
        systems.add(EnginePhase.INPUT, new KeyboardSystem());
        systems.add(EnginePhase.UPDATE, new WeatherSystem());
        systems.add(EnginePhase.UPDATE, new CropGrowthSystem());
    }
}

WorldloomEngine engine = Worldloom.engineBuilder()
    .addModule(new GameModule())
    .build();
```

每帧：

```java
engine.update(Gdx.graphics.getDeltaTime());
```

窗口尺寸变化时通知相机：

```java
engine.resize(width, height);
```

页面退出时调用 `engine.dispose()`；应用退出时再释放资源：

```java
AssetManager.getInstance().dispose();
```

## 4. 配置与游戏系统阶段

| Builder 方法 | 默认值 | 作用 |
| --- | --- | --- |
| `ui(640, 480, 1)` | `640 × 480` | Scene2D UI 的逻辑尺寸与缩放 |
| `game(640, 480)` | `640 × 480` | 游戏相机逻辑尺寸 |
| `cameraZoom(1)` | `1` | 初始相机缩放 |
| `pixelPerfectCamera(config)` | 关闭 | 平滑像素摄像机与扩边世界缓冲 |
| `worldScale(1)` | `1` | 像素到物理世界单位的转换比例 |
| `gravity(0, -9.8)` | 地球重力 | Box2D 重力 |
| `allowPhysicsSleep(false)` | `false` | Box2D 是否允许休眠 |
| `combineTileShapes(true)` | `true` | 是否合并地图瓦片碰撞形状 |
| `legacyBox2dLights(false)` | `false` | 是否启用原 box2dlights 环境光管线 |
| `initialMap("defaultMap")` | `defaultMap` | 新游戏初始地图 |
| `skin("skin/main.json")` | `skin/main.json` | Scene2D Skin 路径 |
| `entityLayer(map, layer)` | 空 | 每张地图的实体对象层 |
| `areaLayers(map, layers...)` | 空 | 显式登记独立区域对象层，名称不限制前缀，提供按图层/标签/编号及几何查询 |
| `physicsLayers(map, layers...)` | 空 | 每张地图的静态物理层 |
| `hiddenLayers(map, layers...)` | 空 | 加载后不由普通地图渲染器绘制的图层；瓦片数据仍可供系统读取 |
| `autoComponents(...)` | `Pos/Render/ZIndex` | 地图对象默认创建的组件 |

游戏模块只能注册到以下稳定阶段，引擎内部系统顺序不向游戏项目开放：

| 阶段 | 用途 |
| --- | --- |
| `INITIALIZE` | 业务管理器和只提供服务的系统 |
| `INPUT` | 游戏输入 |
| `PRE_UPDATE` | 引擎地图事务之后的前置逻辑 |
| `UPDATE` | 时间、天气、角色和一般玩法 |
| `POST_UPDATE` | 坐标、动画、ZIndex 更新后的逻辑 |
| `PRE_RENDER` | 实体绘制前的视觉状态准备 |
| `WORLD_EFFECT` | 世界渲染效果 |
| `POST_AMBIENT` | 环境光之后、点光源之前的效果 |
| `POST_RENDER` | 点光源后的叠加效果 |
| `UI` | ECS UI 之前的游戏 UI 系统 |

同一阶段默认按注册顺序运行，也可以使用 `.before(Type.class)` 或 `.after(Type.class)` 声明游戏系统之间的依赖。循环依赖会在构建 World 前直接报错。

## 5. 资源管线

`AssetManager.loadAssets()` 根据 `assets.txt` 自动识别以下文件：

| 扩展名 | 加载结果 |
| --- | --- |
| `.tmx` | `TiledMap` |
| `.tree` | gdx-ai `BehaviorTree` |
| `.ink.json` | Ink `Story` |
| `.noise.png` | 噪声 `Texture` |
| `.png` | 普通 `Texture` |

4.25.0 起可用 `assets.loadAssets(path -> !path.endsWith(AssetManager.STORY_EXT))`
排除由宿主自行管理的 Ink 剧本。无参入口仍预加载全部默认类型；筛选只影响本次入队，
不影响显式 `loadAsset` 和依赖加载。`getObjects(ext, type)` 只汇总当前已完成加载、类型匹配的资源，
包括显式加载和依赖加载；筛除、尚未入队及加载中的文件不会触发未加载异常，没有匹配项返回空表。
汇总名称仅去掉末尾后缀，不同已加载路径同名仍报错并列出双方路径。
独立 NPC 对话可按语言路径缓存只读 JSON 文本，每场会话再创建自己的 `new Story(json)`，
不能共享可变的 Ink `Story` 或运行状态。

`assets.txt` 必须在打包前由资源模块生成。不要使用 `FileHandle.list()` 扫描 jar 内资源；它在桌面开发目录中可能可用，但打包为 jar 后不可靠。

清单在 `AssetManager` 创建时统一解析：支持 LF/CRLF 换行，去掉行首尾空白与 UTF-8 BOM，
忽略空行，并把反斜杠转为 `/`。`loadAssets()`、`getObjects()` 和公开的 `assetPathList`
共用这一份规范化快照，地图、行为树、Shader 和游戏侧部件索引使用相同路径。
运行期间修改清单不会改变已经加载的资源索引；更新清单后需重启应用以重新读取。
不要修改 `assetPathList` 内容，也不要依赖清单原始换行符。`AssetManifestTest` 无窗口验证
清单格式及 `AssetManager → MapManager → getPhyLayer` 的五图注册链。

单独加载和读取资源：

```java
assets.loadAsset("maps/island.tmx", TiledMap.class);
TiledMap map = assets.getObejct("maps/island.tmx", TiledMap.class);
ObjectMap<String, TiledMap> maps = assets.getObjects(".tmx", TiledMap.class);
```

`getObjects` 按文件名而非目录登记资源；不同目录的同名地图/剧本会明确报错并列出两个路径，
应重命名资源并同步引用。只移除末尾后缀，文件名中间相同的字符串保持原样。

注意：当前公开方法名确实是 `getObejct`，拼写不要擅自改成 `getObject`。

## 6. 使用 Tiled 定义实体

### 6.1 基本约定

1. 在 Tiled 中导入项目使用的 `propertytypes.json`。
2. 在 `ENTITY_LAYERS` 指定的对象层中创建对象。
3. Tiled 对象的 `name` 会成为 Artemis `Tag`。
4. 自定义类属性名必须等于 Java 组件的简单类名，例如 `Pos`、`B2dBody`、`Portal`。
5. 类属性内字段名必须与组件的公共字段名一致。
6. 只有带 `@SerializeParam` 的字段会进入实体快照和存档。

`@SerializeParam(tiled = false)`用于只保存、不允许地图编辑的状态，例如当前加工进度或会话令牌。默认`tiled = true`，现有参数用法不变；`false`字段不进入地图初始镜像，实体创建时保留Java字段初值，运行快照与读档仍完整读写。Tiled类型定义应省略此类字段，地图显式传入会在配置边界报错；`readComponent`同样拒绝这些输入。单实体可调参数的默认值仍维护在Tiled类型中，不用此标记把参数默认值搬进代码。

Worldloom 使用 `fromMap + mapObjectId` 重新关联实体和原始 Tiled `MapObject`。Artemis 运行时 `entityId` 在重建后可能改变，不应作为跨存档的业务主键。

Worldloom 仓库中的 `src/main/resources/propertytypes.json` 是纯引擎类型源，只声明 Worldloom 组件及其依赖类型，不包含任何游戏业务组件。游戏项目供 Tiled 导入的文件应是“Worldloom 类型 + 游戏类型”的并集：升级引擎时先同步引擎类型，再保留或追加游戏自己的类型。Tiled 项目只导入游戏侧这一个完整文件。

合并时遵守以下规则：

- 同名 Worldloom 类型以当前引擎文件为准，字段、默认值和依赖枚举必须一致。
- 游戏类型不得写回 Worldloom 的类型源。
- `id` 在合并后的文件中必须唯一；类型运行时按 `name` 对应 Java 组件简单类名。
- 已废弃的 `OnInteractive` 和 `Prefabricated` 不应继续使用，当前名称是 `Interactive`。

### 6.2 自动组件

默认情况下，每个地图实体都会拥有：

- `Pos`：世界坐标和运行时 MapObject 关联。
- `Render`：纹理帧、翻转、可见性和渲染参数。
- `ZIndex`：渲染顺序，可通过 `followY` 根据 Y 坐标动态计算。

可通过 `WorldloomConfig.Builder.autoComponents(...)` 替换默认组件。自定义类必须是 Artemis `Component`。

### 6.3 自定义可序列化组件

```java
public class Health extends SerializeComponent {
    @SerializeParam
    public int current;

    @SerializeParam
    public int maximum;

    // Texture、Body、监听器等运行时对象在这里重建
    @Override
    public void reload(World world, EntityDatum datum) {
        super.reload(world, datum);
    }

    // 保存前把运行时状态同步回被标注字段
    @Override
    public void beforeSerialization() {
    }
}
```

规则：

- 需要由 Tiled 和存档构建的组件继承 `SerializeComponent`。
- 持久化字段必须是 `public` 且带 `@SerializeParam`。
- `reload(World, EntityDatum)` 在组件字段恢复后执行，用来重建不可 JSON 化的运行时对象。
- `beforeSerialization()` 在生成快照前执行，用来同步派生状态。
- 未标注字段不会保存，这是设计行为。
- `SerializeComponent.reload` 会通过 `fromMap` 和 `mapObjectId` 找回原始 Tiled 对象。需要进入存档的运行时生成实体，应从地图模板的 `EntityDatum` 构建，或由游戏代码提供等价且可恢复的来源信息。

## 7. 内置组件

| 组件 | 用途与关键点 |
| --- | --- |
| `Pos` | 实体 `x/y`；可 `set`、`copy`，并与 `B2dBody` 同步 |
| `Render` | 当前纹理帧、可见性、翻转、偏移、缩放和旋转；只有 `visible` 被序列化 |
| `ZIndex` | 通过 `footY(pos, render)` 共享地面脚点，`followY` 开启后按 `sortY(pos, render)` 排序 |
| `B2dBody` | 根据 Tiled 对象/瓦片对象重建 Body 和 Fixture；支持 `setPos`、`flipX` |
| `StateComp` | 通过枚举简单类名建立 gdx-ai 状态机，保存前记录当前状态 |
| `StoryComp` | 保存 Ink 剧本名称、运行状态和初始节点；语言与具体剧情逻辑由游戏实现 |
| `BTree` | 通过 `treeName` 绑定 `.tree` 资源并以实体作为黑板对象 |
| `NavigationAgent` | 导航系统按需创建的运行时路径状态，不需要在Tiled中挂载 |
| `TileAnimation` | 单个 Tiled 动画，支持 LibGDX `Animation.PlayMode`、暂停和帧查询 |
| `TileAnimations` | 从 tileset 收集多个具名动画（可按 `group` 区分同 tileset 的多个角色），通过 `current` 切换 |
| `LayerSampling` | 把某地图瓦片层采样为实体纹理，可跟随该层动画 |
| `ShaderComp` | 为单个实体选择 `.vert`、`.frag` 和可选 uniform 处理类 |
| `Portal` | 描述 `targetMap`、`targetPosEntity` 并发起跨地图迁移 |
| `Direction` | 保存水平、垂直和正交方向 |
| `InputProcess` | 反射创建游戏侧 `InputProcessing`，`enabled` 控制是否更新 |
| `Interactive` | 反射创建游戏侧 `OnInteractListener`，支持独占交互标记 |
| `Owner` | 保存归属者实体 ID，适合装备、建筑或其他实体归属关系 |
| `User` | 保存当前使用者实体 ID，适合载具、座位或临时占用关系 |
| `Slice` | 标记动画帧采用逐层切片渲染，由 `SliceSystem` 构建伪 3D 精灵 |
| `PointLight` | 传统 box2dlights 点光源参数，由 `PointLightSystem` 创建、更新和释放 |
| `Player` | 无字段的玩家标识组件 |
| `Inert` | 让实体退出多种逻辑和渲染系统的处理 |
| `LastId` | 保存序列化前的运行时实体 ID，仅用于重建过程中的关联 |
| `SoarHeight` | 表示实体的视觉悬浮高度 |
| `TopDownPointLight` | 俯视角点光源参数；运行时光源由 `TopDownShadowSystem` 创建和释放 |
| `LightBeam` | 世界空间的柔边光束，可独立使用或跟随同实体的俯视角点光源 |
| `TopDownShadow` | 标记精灵参与俯视角阴影，同时产生阴影并接收其他精灵的阴影 |
| `Script` | 当前为空的预留组件，尚无执行它的引擎系统 |

`PosFollowBodySystem` 会让 `Pos` 跟随 Box2D Body。直接改 `Pos` 后若实体拥有 Body，应同时调用 `b2dBody.setPos(pos)`。

`Slice` 需要同时挂载 `Render` 和 `TileAnimation`。引擎会暂停该动画的普通逐帧播放，把动画帧反转后写入 `Render.textureSheets`，并按 `0.75` 世界单位逐层偏移。游戏项目不需要再注册切片系统。

迁入 Worldloom 的通用组件使用约定：

- `Owner.id`：归属者实体 ID，默认值为 `-1`。适合表达“物品属于谁”；实体 ID 会随存档保存，但业务层仍应负责在实体删除或重建时维护关系。
- `User.id`：当前使用者实体 ID，默认值为 `-1`。适合表达“载具或设备正在被谁使用”，不用时应恢复为 `-1`。
- `Slice`：无字段标记组件，必须与 `Render + TileAnimation` 同时存在。`SliceSystem` 已由引擎自动安装，不要在游戏模块重复添加。
- `PointLight`：传统 box2dlights 光源，必须与 `Pos` 同时存在，并要求 `WorldloomConfig.Builder.legacyBox2dLights(true)`。`offsetX/offsetY` 是相对实体坐标，`distance` 是光照半径，`color` 是光色，`rays` 是射线数，`onOff` 控制开关，`followRotation` 默认true，按实体纹理旋转更新相对位置。运行时 `light` 字段由引擎管理，不进入存档。

Tiled 中只需给对象添加对应类属性。代码创建时可直接填写数据字段，例如：

```java
Owner owner = world.getMapper(Owner.class).create(itemId);
owner.id = playerId;

PointLight light = world.getMapper(PointLight.class).create(lampId);
light.offsetX = 8f;
light.offsetY = 20f;
light.distance = 96f;
light.color = new Color(1f, 0.82f, 0.55f, 1f);
light.rays = 64;
light.onOff = true;
```

### 7.1 动画切换

在 tileset 的动画瓦片上添加名为 `TileAnimation` 的类属性，并设置 `name`、`playMode`、`offsetX`、`offsetY`。实体挂载 `TileAnimations` 后：

```java
TileAnimations animations = world.getMapper(TileAnimations.class).get(entityId);
animations.changeAnimation("run");

TextureRegion frame = animations.getKeyFrame();
boolean ending = animations.isLast(1);
boolean finished = animations.isAnimationFinished();
```

`TileAnimation.initialize`可重复初始化，不累加旧时长。倒播按倒序各帧自身时长循环；`LOOP_PINGPONG`不重复端点（3帧为1232123）；`LOOP_RANDOM`每个平均帧时长只抽样一次，同一时间重复查询保持同帧，修改帧时长同步重算步长。

#### 多角色共用 tileset（`group`）

多个角色合在一个 tileset 里时，给每个角色全部动画瓦片的 `TileAnimation` 填同一个 `group`（如 `slime_green`）。实体按放置瓦片所属分组收集动画表和帧碰撞形状（`FixDef`），不同分组的同名动画（`idle`、`run`）互不干扰；放置的瓦片可以是该角色任意一帧（不必是带 `TileAnimation` 的首帧，按帧引用反查分组）。`group` 留空表示不分组，行为与旧版本一致：整个 tileset 的动画都归该实体，同名动画取第一个。

### 7.2 左右翻转

纹理、Body 和动画帧形状需要保持一致：

```java
boolean flip = direction.horizontal == HorizontalDir.LEFT;
render.flipX = flip;
b2dBody.flipX(render.keyframe.getRegionWidth());
b2dBody.needFlipX = flip;
```

`needFlipX` 会让之后按动画帧新建的形状使用同一方向。目前形状翻转主要针对圆形与矩形。

## 8. 事件总线

获取并派发事件：

```java
EventSystem events = world.getSystem(EventSystem.class);
events.dispatch(event);
```

事件对象既是输入参数，也是同步返回值容器。派发完成后可读取系统写回的字段。

### 8.1 实体事件

| 类型 | 输入/结果 |
| --- | --- |
| `BUILD_ALL` | 从当前地图的 `EntityData` 构建全部实体 |
| `BUILD_ENTITY` | 输入 `entityDatum`；返回 `entityId`、`entity` |
| `BUILD_ENTITIES` | 输入 `entityData` |
| `DELETE_ENTITY` | 输入 `entityId` |
| `DELETE_ALL` | 删除全部实体 |
| `DEL_AND_CREATE_ALL` | 可选输入 `entityData`，删除后重建 |
| `FILTER_DEL_ALL` | 输入 `entityTags`，保留这些 Tag 对应实体 |
| `SERIALIZER_ENTITIES` | 返回 `serializerEntitiesStr` |
| `CREATE_ENTITY_DATUM` | 输入 `entityId`；返回 `entityDatum` |

`CREATE_ENTITY`、`CREATE_PREFAB`、`GET_MAP_OBJECT`、`ADD_AUTO_COMP` 常量仍存在，但当前 `EntityFactory` 没有处理这些分支，不应作为公开工作流使用。

示例：

```java
EntityEvent request = new EntityEvent(EntityEvent.CREATE_ENTITY_DATUM);
request.entityId = playerId;
events.dispatch(request);
EntityDatum snapshot = request.entityDatum;
```

### 8.2 其他事件

| 事件 | 类型 |
| --- | --- |
| `UIEvent` | `REGISTER`, `SHOW`, `HIDE`, `ONLY_SHOW`, `HIDE_ALL`, `GET_TABLE` |
| `CameraEvent` | `SET_TARGET`, `RESIZE`, `JUMP_POS`, `UPDATE_ZOOM` |
| `InteractEvent` | `SHORT_PRESS`, `LONG_PRESS` |
| `MapEvent` | `CHANGE_MAP` |
| `B2dEvent` | `DEL_TILE_COLLIDER`, `CREATE_TILE_COLLIDER` |
| `SystemEvent` | `RESTORE_PROPS` |

## 9. 物理与碰撞

物理时间只由`B2dSystem.processSystem()`推进。`delTileCollider()`及`delAllCollider()`仅清理碰撞体，不额外执行物理步进；必须在接触回调之外、Box2D世界未锁定时调用。

小型后台图只有静态刚体且没有接触或关节时跳过原生物理步进。任何非静态体进入该图后，在下一次固定步立刻纳入计算。观察图和大型物理世界保持常规步进，角色日程与寻路照常执行。

物理使用60Hz固定子步；全图共用余量与步数，每帧最多补6步（约100ms），更长帧只保留预算内时间，避免一次大步或无界补算。小于一步的时间累积到后续帧，零delta不步进；`WorldloomEngine.update`在执行系统前拒绝负值、NaN与无穷delta。其它业务与渲染仍每帧正常更新，不重复运行整个ECS。补步期间保留同帧施加的力，完成后恢复各World原有自动清力设置；连续控制优先在PRE_PHYSICS设置速度，短于物理步的帧不会单独触发接触结算。

4.14.1起，导航在每个实际子步前使用实时Body位置与当前路径点再次限速，防止高刷新率或同帧多步越过近处路径点；此过程不重复推进状态机或重做A*。

物理之后若根据真实位移统计训练/里程或检查速度，使用`B2dSystem.getLastStepSeconds()`读取该帧实际推进秒数；返回0表示尚未累积到一步。不要把一次固定子步的位移除以更短的渲染delta，否则高刷新率下会误判超速或减少训练收益。普通玩法计时仍使用世界delta。

`B2dSystem` 根据 `PHY_LAYERS` 创建地图静态碰撞体，根据实体的 `B2dBody` 创建动态对象。Tiled 瓦片对象可通过 `FixDef` 类属性配置 Fixture：

实体的 `B2dBody` 类属性负责 Body 本身：`defType` 选择 `StaticBody`、`KinematicBody` 或 `DynamicBody`，`defFixed` 控制固定旋转，`linearDamping` 设置线性阻尼。

- `density`
- `friction`
- `restitution`
- `isSensor`
- `sensorType`
- `categoryBit`
- `maskBits`
- `listenerSimpleName`

碰撞分类通过 `CategoryBits` 枚举解析：

```java
short mask = CategoryBits.getMask("I,II");
```

当前解析器直接按逗号分隔并调用 `Enum.valueOf`，名称区分大小写且不要在逗号两侧加入空格。

游戏侧监听器继承以下基类之一：

- `EcsContactListener`：普通 ECS 碰撞监听。
- `SensorContactListener`：传感器监听。
- `ShapeContactListener`：形状级监听。

监听类由 `listenerSimpleName` 反射查找，并必须提供构造器：

```java
public PlayerContact(Entity entity) {
    super(entity);
}
```

Box2D 传感器通常只可靠触发 `beginContact` / `endContact`，不要依赖其 `preSolve` / `postSolve`。

当 LibGDX 日志级别为 `Logger.DEBUG` 时，`RenderPhysicsSystem` 会绘制 Box2D 调试形状。

## 10. 渲染、相机、光照与 Shader

渲染顺序：普通地图层 -> Shader 瓦片层 -> 实体批次 -> 物理调试 -> UI。实体按 `ZIndex` 排序，`Render.visible` 控制是否绘制，`Inert` 实体会被多个渲染/更新系统排除。

常驻多地图模式下，`TiledMapSystem.getCurrent()` 表示本机观察地图。实体绘制先检查 `MapMembership.mapId`，再将精灵实际绘制矩形与世界相机视域相交，只排序当帧可见的绘制任务。相机视域采用像素对齐和扩边后的实际相机；精灵边界包含偏移、离地高度、缩放、原点、旋转以及全部堆叠层，实体中心在屏外而图片仍在屏内时继续绘制。裁剪不会改写 `Render.visible`、添加 `Inert`、删除实体或取消注册，动画、寻路、物理、状态与持续伤害照常推进。含自定义 `ShaderComp` 的精灵保守跳过几何裁剪，避免未知顶点位移造成误隐藏。

阴影、灯光、倒影等影响范围可能进入画面，即使主体图片已在屏外，也不能共用主体的裁剪结果。引擎阴影和两套灯光只按观察地图隔离，光线遮挡绑定观察图的独立Box2D世界；`LayerSampling` 在所属图被观察时才创建采样资源。书本地图和Scene2D界面不使用世界精灵裁剪。

游戏自己实现的世界表现系统也需要限定观察地图，例如独立倒影缓冲、波纹、气泡和伤害跳字：

```java
if (!MapVisibility.inViewedMap(world, entityId)) return;
```

`org.worldloom.render.MapVisibility` 也提供 `inViewedMap(world, mapId)`，适合固定坐标的表现。只在绘制或表现资源生成处过滤；生命、日程等业务系统不得使用该条件停止后台实体更新。无 `MapMembership` 的旧实体仍保留旧式显示行为，常驻模式的新实体应由标准构建流程赋予归属。

### 10.1 相机跟随

```java
CameraTarget target = new CameraTarget("PLAYER");
target.activeWidth = 40;
target.activeHeight = 40;
target.eCenterX = 140;
target.eCenterY = 90;
target.progress = 0.03f;

CameraEvent event = new CameraEvent(CameraEvent.SET_TARGET);
event.target = target;
events.dispatch(event);
```

立即跳转到某位置：

```java
CameraEvent jump = new CameraEvent(CameraEvent.JUMP_POS);
jump.pos = playerPos;
events.dispatch(jump);
```

#### 平滑像素摄像机

像素风项目使用最近邻采样时，连续摄像机位置会让不同精灵边缘分别跨越屏幕像素，产生闪烁；直接取整摄像机又会形成逐像素阶梯移动。可在应用配置中启用平滑像素摄像机：

```java
WorldloomConfig.builder()
    .pixelPerfectCamera(PixelPerfectCameraConfig.enabled())
    // 其它配置
    .build();
```

引擎会使用当前 BackBuffer 尺寸建立一圈扩边的世界缓冲。世界渲染时摄像机对齐屏幕像素，合成时再用逻辑摄像机与对齐位置之间的小数差整体移动缓冲。该模式不会修改实体坐标，也不会把纹理过滤改为线性；UI 在世界缓冲合成后单独绘制。

窗口尺寸变化后，世界缓冲会在下一帧自动重建，因此不需要游戏项目额外处理。默认一像素扩边已经足够；特殊后处理需要更宽采样范围时可以使用 `PixelPerfectCameraConfig.enabled(pixels)`。

4.19.3起，世界缓冲和阴影缓冲集合均在新资源完整创建后才替换旧资源，部分创建失败会清理已分配资源。没有日光投影者和开启的点光源时不分配阴影缓冲；点光源缓冲仅在实际使用时调整尺寸。这些内部优化不改变配置、投影到其它对象的规则或UI字体采样。

游戏系统如果在 `WORLD_EFFECT`、`POST_AMBIENT` 或 `POST_RENDER` 阶段自行使用 `FrameBuffer`，结束临时缓冲后必须恢复世界目标：

```java
private PixelPerfectRenderSystem pixelPerfectRenderSystem;

temporaryBuffer.end();
pixelPerfectRenderSystem.resumeWorldTarget();
```

关闭该模式时，`resumeWorldTarget()` 是空操作，同一套游戏系统无需分支判断。引擎内置阴影以及 Island 使用的海洋缓冲均遵循这个约定。

### 10.2 Shader

`.vert` 和 `.frag` 文件由 `ShaderManager` 读取为源码。给实体挂载 `ShaderComp`，填写 `vertexName` 和 `fragmentName`。如需每帧设置 uniform，创建 `ShaderUniforms` 子类：

```java
public class HurtUniforms extends ShaderUniforms {
    public HurtUniforms(Entity entity) {
        super(entity);
    }

    @Override
    public void setUniforms(float delta) {
        super.setUniforms(delta);
        // 引擎已提交上一批、绑定本程序；这里只设置本实体的参数。
        shaderProgram.setUniformf("u_time", iTime);
    }
}
```

然后把 `ShaderComp.uniformSimpleName` 设为 `HurtUniforms`。该类必须位于 `ReflectionManager` 配置的游戏根包下。

4.19.4起，实体Uniform回调在Batch完成旧绘制、切换到目标程序后执行，同程序的不同参数也隔离提交。4.19.5补齐普通实体快速路径：无自定义程序时直接绘制，不切换Shader或额外flush。回调仅设置本实体的表现参数，不能切换Batch、持有它或承担游戏逻辑计时；辅助纹理使用非0号槽，引擎在绘制前恢复0号槽。回调或绘制异常时仍恢复原Batch程序。旧式单程序配置的 `ShaderComp` 独占自己编译的程序，重载先释放旧程序；源码缺失、编译或回调构造失败会清空结果并回退普通绘制。通过`EntityDeleter`删除、直接`world.delete`/移除ShaderComp及世界退出均回收程序，重复释放安全；移除Render、隐藏或切图不会释放仍挂载的ShaderComp。源纹理与Shader源码仍由应用资源容器持有。

#### 4.31.0 命名着色器切换

在 Tiled 的同一个 `ShaderComp` 中填写 `shaderSet=data/actor_shaders.json`，`initialShader` 留空即普通绘制，也可填一项效果名。文件相对游戏资源根目录。示例中的 shader 和回调由游戏提供。

```json
{"shaders":[
  {"name":"HIT","vertex":"shader/default","fragment":"shader/hit","uniforms":"HurtUniforms","padding":0},
  {"name":"WIND","vertex":"shader/wind","fragment":"shader/default","padding":4}
]}
```

在状态切换或场景变化时，绘制前调用 `shader.changeShader("HIT")`。未知名称返回 false 并保留当前效果。`currentShader()` 查询当前名称，`resetShader()` 或切换到保留名 `NORMAL` 恢复普通绘制。每次只激活一个效果。运行中的临时选择不写入存档，读档时由游戏状态决定。不要从 uniform 回调内部切换。

设置了 shaderSet 后优先使用该文件。按世界首次加载配置，按顶点、片元和回调名共用程序，退出世界统一释放。每个实体的每个选项各有回调实例，回调每次绘制都需写全本次参数，不能释放共享程序。切换不触发编译。配置错误回退普通绘制，单个选项加载失败跳过该项。padding 单位为世界源像素，0 适用于不位移的片元效果，正值覆盖最大位移，默认 -1 保守跳过裁剪。原有单程序可以用 DEFAULT 切回。

`B2dBody.collectContactFixtures(category, output)` 将接触追加到复用的 Bag，使用后立即 clear。保留原 getContactFixtures 接口。
`LongPressListener.acceptsKey(keycode)` 可过滤键位。只关心短按时令 `needsLongPress()` 返回 false。没有监听请求到时通知时，标准键只记录按下时间，在松开时判定是否短于 500 毫秒。旧监听器默认行为不变。

### 10.3 Shader 瓦片层

需要用自定义 Shader 绘制海洋等完整瓦片层时，不要先把图层采样为全地图纹理。实现 `TileLayerShaderUniforms`，并在每次绘制前显式绑定辅助纹理和 Uniform：

```java
public final class WaterUniforms implements TileLayerShaderUniforms {
    @Override
    public void apply(TiledMap map, ShaderProgram shader, float delta) {
        noiseTexture.bind(1);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        shader.setUniformi("u_noise", 1);
    }
}
```

创建引擎时把图层配置交给 `WorldloomBuilder`：

```java
WorldloomEngine engine = Worldloom.engineBuilder()
    .addShaderTileLayer(new TileLayerShaderConfig(
        "WATER", "water_layer", "water", new WaterUniforms()))
    .build();
```

对应 Tiled 图层可保持显示以方便编辑，并用 `WorldloomConfig.builder().hiddenLayers("island", "WATER")` 在游戏加载时关闭普通地图层绘制。`ShaderTileLayerRenderSystem` 仍会直接绘制摄像机范围内的该图层瓦片并保留 Tiled 动画；隐藏配置不会删除瓦片或禁止显式采样。系统由引擎固定安排在普通地图与实体批次之间；游戏项目不应再次注册该系统。`TileLayerShaderUniforms.initialize` 适合缓存资源，`dispose` 用于释放实现类自行创建的资源。辅助纹理由 AssetManager 持有时不要重复释放。

瓦片层顶点 Shader 应从 `a_position.xy` 传出世界坐标，不能用单块瓦片的 `v_texCoords` 推导整张地图坐标。

### 10.4 环境光后的游戏系统

天气、云影、海洋等具体视觉效果属于游戏项目。游戏侧系统需要在环境光之后、俯视角点光源和 UI 之前合成时，注册到 `POST_AMBIENT`：

```java
systems.add(EnginePhase.POST_AMBIENT, gameCloudShadowSystem);
```

`POST_AMBIENT` 只定义执行阶段，不依赖任何天气类型或 Shader。游戏侧仍拥有系统的配置、资源和生命周期；Worldloom 负责保证环境光不会覆盖该效果，后续点光源仍可照亮它，并且效果不会覆盖 UI。

### 10.5 光照

需要原 box2dlights 管线时，在 `WorldloomConfig` 中设置 `.legacyBox2dLights(true)`。`LightSystem` 与引擎 Box2D World 和相机协同更新；关闭时保留系统，但不启用实际光照流程。实体挂载 `PointLight + Pos` 后，`PointLightSystem` 会自动创建光源并同步位置，游戏项目不应重复注册该系统。

#### 动态环境光与地图配置

`DynamicAmbientLight` 根据游戏时间更新环境光，并根据 `TiledMapSystem` 的当前地图选择配置。引擎不限定游戏的时间系统；游戏侧时间系统只需实现 `AmbientLightTimeSource`：

```java
public class DateTimeSystem extends BaseSystem implements AmbientLightTimeSource {
    public int hour;
    public int minute;

    @Override
    public int getHour() {
        return hour;
    }

    @Override
    public int getMinute() {
        return minute;
    }
}
```

`AmbientLightProfile.hourly(...)` 接收严格 24 个 `Color`，分别表示 0 点到 23 点的颜色。系统根据当前分钟向下一小时颜色平滑插值。`AmbientLightProfile.constant(...)` 创建全天不变的配置，适合室内或不受世界昼夜影响的地图：

```java
AmbientLightProfile worldProfile = AmbientLightProfile.hourly(hourlyColors);
AmbientLightProfile indoorProfile = AmbientLightProfile.constant(
    new Color(1f, 1f, 1f, 1f)
);

AmbientLightConfig lightConfig = new AmbientLightConfig(worldProfile)
    .setMapProfile("house", indoorProfile)
    .setMapProfile("shop", indoorProfile);
```

构建引擎时，把时间和光照配置交给 `WorldloomBuilder`，并把时间系统注册为游戏系统：

```java
DateTimeSystem dateTimeSystem = new DateTimeSystem();
TopDownShadowConfig shadowConfig = new TopDownShadowConfig();
SunLightConfig sunConfig = new SunLightConfig();
WorldloomEngine engine = Worldloom.engineBuilder()
    .configureLighting(dateTimeSystem, lightConfig, shadowConfig, sunConfig)
    .addModule(systems ->
        systems.add(EnginePhase.UPDATE, dateTimeSystem))
    .build();
```

地图选择规则：

1. 当前地图通过 `setMapProfile(mapName, profile)` 配置过时，使用该地图的配置。
2. 当前地图没有专用配置时，自动使用 `AmbientLightConfig` 的默认配置。
3. 地图切换后不需要手动通知动态光照系统，下一帧会根据新的当前地图自动选择配置。

游戏侧只提供时间来源和配置，不直接注册光影引擎系统。Worldloom 会统一安排 `DynamicAmbientLight`、`DynamicSunLight`、`TopDownShadowSystem`、`LightSystem` 与 UI 的顺序。

### 10.6 俯视角太阳光、点光源与精灵阴影

`TopDownShadowSystem` 使用同一套纹理高度投影处理太阳光和点光源。太阳光只产生阴影；`TopDownPointLight` 使用 box2dlights 生成实际光照，同时使用纹理高度生成阴影。系统逐个渲染并累加点光源，因此不同点光源的阴影不会错误遮挡其他点光源。

4.25.10 起，有可见俯视角点光时保存场景颜色。逐灯按“场景原色 × box2dlights 光照 RGB × 阴影可见度”贡献光照，与传统 diffuse 点光的材质颜色响应一致。光照贡献累加到环境光后的世界目标，保留原画面 alpha。场景颜色纹理按世界缓冲尺寸复用，采样使用主视口 UV，阴影和灯光图仍使用对齐后的 UV。

4.27.1 起，逐灯传递光源所属实体。同一实体上的 `TopDownPointLight` 与 `TopDownShadow` 自动排除本灯对灯具自身的受影遮罩。点光接收遮罩按精灵轮廓覆盖背后的阴影。4.28.0 起，`castOwnShadow` 默认 false，所属实体对本灯的地面投影和对象遮挡均关闭；设为 true 时恢复本灯产生的所属实体投影。所属实体始终接受本灯照明，其它灯及太阳仍按各自规则计算阴影。每灯仅在高度图排除对象变化时重建，复用现有缓冲。

4.28.1 起，太阳光空间投影范围由视域尺寸直接计算，原点吸附到光空间纹素网格并预留一纹素覆盖余量。日光和点光最终柔化的采样方向由世界纹素坐标确定，保持相机移动时的边缘采样稳定；缓冲分辨率和采样次数沿用原配置。

4.28.2 起，俯视角点光在合成时根据 `LightSystem.setAmbientLight` 写入的实际环境亮度平滑调整贡献。全暗时保留配置强度，环境增亮时逐渐减弱。引擎动态环境光和游戏运行时覆盖共用这个入口，灯具继续使用原有 Tiled 配置。

4.28.3 起，太阳自阴影的高度图保留可见精灵在视窗外的轮廓和纵深扩展。高度图按原纹素精度扩容并复用缓冲，最终遮罩仍按原相机范围合成。

4.28.4 起，俯视角点光取太阳阴影和环境光合成前的场景原色，让局部灯光能照亮处在太阳阴影里的表面。前方点灯的受光射线从精灵纵深的前缘出发，按已有高度图继续检测遮挡。太阳自阴影、点光地面投影和灯具自身投影选项继续沿用原规则。

4.28.5 起，逐灯合成和地面纵深扩展按照明覆盖范围绘制，边缘余量计入灯光模糊、阴影柔化与相机对齐。排除灯具自身时，高度图扩展按本灯受光射线的采样范围绘制，公用高度图覆盖完整视口。根据实际投影纵深限制扩展采样行，接收射线在完全遮挡后结束。

4.28.6 起，阴影源缓冲采用偶数高度，阴影相机纵向对齐到最近的两行采样网格点。半高地面遮罩与高度图在相机移动或扩容时保持原有的世界行配对，主视口用带符号的纹素差补偿阴影视图偏移。

太阳轨迹与阴影渲染使用不同配置：

```java
TopDownShadowConfig shadowConfig = new TopDownShadowConfig()
    .setSunShadowOpacity(0.52f)
    .setHeightRange(256f)
    .setResolutionScale(0.5f)
    .setDefaultSunEnabled(false)
    .setMapSunEnabled("world", true);

SunLightConfig sunConfig = new SunLightConfig()
    .setReference(6f, 0f)
    .setDailyBearingSweepDegree(-360f)
    .setElevationRange(26.56505f, 51.34019f);

WorldloomEngine engine = Worldloom.engineBuilder()
    .configureLighting(dateTimeSystem, lightConfig, shadowConfig, sunConfig)
    .addModule(systems ->
        systems.add(EnginePhase.UPDATE, dateTimeSystem))
    .build();
```

`SunLightConfig` 描述太阳本身，不描述角色阴影。默认以 6 点、屏幕 3 点方向为轨迹参考点，并在 24 小时内顺时针旋转完整一圈。太阳在 6、12、18、24 点依次位于钟表的 3、6、9、12 点方向。`TopDownSunLight` 自动把太阳方位增加 180 度得到光线传播和阴影方向，因此阴影始终位于物体背向太阳的一侧。

`TopDownShadowConfig` 默认在所有地图启用太阳阴影，以兼容未配置地图规则的游戏。游戏也可以使用 `setDefaultSunEnabled(false)` 默认关闭，再通过 `setMapSunEnabled(mapName, true)` 只为室外地图开启。关闭太阳阴影不会关闭俯视角点光源及其阴影，地图切换后下一帧自动应用新配置。

太阳高度每 12 小时完成一次最低点到最高点再回到最低点的变化。默认最低高度为 `26.56505` 度，最高高度为 `51.34019` 度。阴影投影比例由 `1 / tan(太阳高度)` 实时计算，因此在 6、12、18、24 点依次形成约 `2.0 -> 0.8 -> 2.0 -> 0.8` 倍。太阳阴影不会在夜间被代码关闭；夜间是否容易观察由环境光亮度决定。

系统顺序由 Worldloom 内部固定：先更新时间和太阳，再绘制地图与实体，随后合成俯视角阴影，最后执行 box2dlights 与 UI。游戏项目不应直接注册这些引擎内部系统。

在 Tiled 的 `propertytypes.json` 中添加并挂载以下组件：

- `TopDownShadow`：挂载它的可见 `Render + Pos + ZIndex` 实体产生并接收俯视角阴影。`depth > 0`指定源像素纵深；未设置时取纹理绘制宽度的五分之一。
- `TopDownPointLight`：需要 `Pos`，可配置 `offsetX`、`offsetY`、`height`、`distance`、`color`、`rays`、`onOff`、`followRotation` 和 `castOwnShadow`。

- `LightBeam`（5.2.0 起）需要 `Pos`，光束沿直线加亮画面。它不检测光路遮挡，落点照明和投影由可选的 `TopDownPointLight` 负责。

**配置光束**

导入引擎的 `propertytypes.json` 后在 Tiled 给实体添加 `LightBeam` 类属性。引擎自动在 `POST_AMBIENT` 安装 `LightBeamSystem`，项目可用同阶段的 `.before(LightBeamSystem.class)` 和 `.after(LightBeamSystem.class)` 控制绘制顺序。

| 形状 | startWidth | middleWidth | endWidth |
| --- | ---: | ---: | ---: |
| 扩散 | 6 | -1 | 256 |
| 平行 | 16 | -1 | 16 |
| 收束 | 64 | -1 | 0 |
| 中间鼓起 | 0 | 48 | 0 |
| 中间变窄 | 48 | 8 | 48 |

宽度为完整源像素宽。`middleWidth` 取负值时从起点到终点线性过渡，非负时分别插值到中点、终点。`glowRadius` 控制起点光晕，0 关闭。纵向透明度从 `startAlpha` 过渡到 `endAlpha`，末段按 `endFade` 比例淡出，填 0 可保留末端硬边。`useAmbient` 默认与点光共用环境光衰减。

独立模式下，`startX/Y` 和 `endX/Y` 都相对实体左下角，坐标与点光的 `followRotation` 规则相同。`color` 配置颜色和整体透明度。下例沿实体局部正 X 方向发出宽 12 像素的平行光。

```xml
<property name="LightBeam" type="class" propertytype="LightBeam">
 <properties>
  <property name="startX" type="float" value="16"/>
  <property name="startY" type="float" value="8"/>
  <property name="endX" type="float" value="144"/>
  <property name="endY" type="float" value="8"/>
  <property name="startWidth" type="float" value="12"/>
  <property name="endWidth" type="float" value="12"/>
 </properties>
</property>
```

将 `linkPointLight` 设为 true 时，终点位置与颜色直接取同实体的 `TopDownPointLight`。起点仍由光束的偏移和旋转设置决定。任一组件的 `onOff` 关闭、点光缺失或两端重合时，绑定光束都不绘制。在 `PRE_RENDER` 更新该点光的偏移即可同步移动落点，光束即使只有中段进入视野也能显示。

两种点光源均可在Tiled中设置布尔字段`followRotation`。默认true时，`offsetX/offsetY`以未旋转的实体绘制矩形左下角为基准，单位为实体缩放后的源像素（尚未乘世界缩放）。系统使用`Render`的实际绘制偏移、原点、缩放和旋转角度把此点转换到世界坐标，适用于船只等绕自定义原点旋转的实体。关闭该选项或实体没有`Render`时，使用固定实体偏移：

```text
(Pos.x + offsetX, Pos.y + offsetY) * WORLD_SCALE
```

阴影高度不需要在组件中填写。系统使用精灵实际绘制位置计算脚点：

```text
地面脚点Y = Pos.y + Render.offsetY + ZIndex.footOffsetY × abs(Render.scaleHeight)
排序层级 = 地图像素高度 - (地面脚点Y + ZIndex.sortOffsetY)
投影脚点Y = (地面脚点Y + SoarHeight.height) × WORLD_SCALE
像素高度 = max(0, 像素世界Y - 投影脚点Y)
```

5.0.0 起，在 Tiled 的 `ZIndex` 上配置 `footOffsetY`（源像素，默认 0 对齐绘制底边，正值向上，负值向下）。例如 32×32 精灵待机帧底部留白 13 像素就填 13，跳跃帧沿用该值。游戏侧倒影、脚印等调用 `zIndex.footY(pos, render)` 获取地图像素坐标。无 Render 时按原尺寸且无绘制偏移计算。

`sortOffsetY` 仅在 `followY` 开启时参与排序，单位为地图像素，默认 0，正值让精灵更早绘制，负值更晚。固定层级继续直接使用 `index`。从 4.x 升级时，删除 `TopDownShadow.footOffsetY` 和 `ZIndex.offset`，真实脚点移入 `ZIndex.footOffsetY`，纯遮挡修正移入 `sortOffsetY`。已经由 Render 提供的动画偏移无需重复填写。

高度图/接收片元将脚点以下高度按0处理；太阳投影体保留有符号高度以维持前后面与侧面连续，地下部分由深度比较排除，不会从地下向地上投影。系统每帧读取当前 `Render.keyframe`，支持 `textureSheets`、缩放、翻转、旋转及动画偏移。

运行时可以调整太阳方位和高度：

```java
TopDownShadowSystem shadows = world.getSystem(TopDownShadowSystem.class);
shadows.getSunLight().setSunBearingDegree(35f);
shadows.getSunLight().setElevationDegree(50f);
```

太阳阴影长度不提供固定倍率配置，只由太阳高度计算。地面投影和精灵接收阴影共用光空间深度图；深度图比较排除同一实体，原高度图射线继续处理自阴影。`heightRange` 是高度图可表示的最大世界高度；超过它的高度会被截断。`resolutionScale` 控制阴影缓冲区相对窗口的分辨率，默认 `0.5`，提高它会改善边缘精度并增加填充与显存开销。

俯视角光影使用的 GLSL 位于引擎资源目录 `shader/topdown/`。系统通过 `ShaderManager` 按完整 internal/classpath 路径加载，不再把 Shader 字符串写在 Java 类中。`ShaderManager` 仍优先使用游戏 `assets.txt` 中的同名文件，找不到时才回退读取引擎内置资源。4.19.3起按完整路径、目录后缀和文件名建立首次匹配索引，成功读取的UTF-8源码在当前资源会话中复用；退出资源容器后失效，旧句柄不可访问新会话。运行时修改Shader文件需重建资源会话；ShaderProgram仍由创建方释放。

### 10.7 图层采样

`SamplingUtils.getInstance().samplingLayer(map, layerName)` 可直接把一个瓦片层渲染到 `TextureRegion`。`LayerSampling` + `LayerSamplingSystem` 则将这项能力绑定到 ECS 实体，并处理动画层的逐帧采样。返回纹理由 FrameBuffer 持有，长期反复创建时应自行规划释放时机。

## 11. 输入与实体交互

`InputManager` 维护全局 `InputMultiplexer`：

```java
InputManager.addProcessor(processor);
InputManager.removeProcessor(processor);

boolean held = InputManager.isKeyPressed(Input.Keys.W);
boolean once = InputManager.isKeyJustPressed(Input.Keys.SPACE);

InputManager.ENABLE = false; // 全局禁用按键查询
```

### 11.1 实体输入处理器

游戏侧创建无参 `InputProcessing` 子类：

```java
public class PlayerInput extends InputProcessing {
    @Override
    public void update() {
        // 每个 ECS tick 调用
    }
}
```

在 Tiled 的 `InputProcess` 属性中设置：

- `simpleName = PlayerInput`
- `enabled = true`

`InputProcessSystem` 只更新启用的处理器。`InputProcessing.dispose()` 会注销其长按监听器；自定义释放逻辑应保留这一行为。

### 11.2 长按

实现 `LongPressListener`，并通过 `InputManager.addLongPressListener(listener)` 注册。停止使用时调用对应的 `removeLongPressListener`。4.19.6起长按处理器始终排在普通输入处理器之后，重复登记同一监听器不会增加回调；最后一个监听器退出时取消待触发计时并解绑。移除处理器不会夺回其它页面已经设置的输入入口，`clear()`同时清空监听和计时，后续可重新登记。`InputProcess.reload()`先释放旧处理器，避免读档重载留下监听。

### 11.3 交互

给可交互实体挂载 `Interactive`，把 `simpleName` 设为游戏侧 `OnInteractListener` 子类名。监听器必须提供 `(Entity)` 构造器：

```java
public OpenChest(Entity entity) {
    super(entity);
}
```

通过 `InteractEvent(fromId, toId, InteractEvent.SHORT_PRESS)` 或 `LONG_PRESS` 发起交互。给监听器类添加 `@ExclusiveInteract` 可标记为独占交互。

## 12. 状态机与行为树

### 12.1 状态机

游戏状态定义为实现 `State<Entity>` 的枚举。`StateComp` 根据简单类名扫描游戏包、创建状态机，并在保存前记录当前枚举状态。

```java
public enum PlayerState implements State<Entity> {
    IDLE;

    @Override public void enter(Entity entity) {}
    @Override public void update(Entity entity) {}
    @Override public void exit(Entity entity) {}
    @Override public boolean onMessage(Entity entity, Telegram telegram) {
        return false;
    }
}
```

在 Tiled 的 `StateComp` 中填写该枚举的简单类名和初始状态。状态类必须位于反射根包内。

`EceState` 是额外带有 `initialize(Entity)` 方法的便捷接口，但当前 `StateComp` 和 `StateSystem` 不会自动调用该方法；使用它时应由游戏代码自行完成初始化。

### 12.2 行为树

`.tree` 文件会自动加载。实体挂载 `BTree` 并设置 `treeName` 后，`reload` 会把该实体设为行为树对象，`BTreeSystem` 每帧调用 `step()`。

自定义叶节点继承 `EcsLeafTask`，可直接访问：

- `world`
- `entity`
- `entityId`
- `entityTag`
- `tagManager`

内置叶节点：

| 叶节点 | 参数 | 用途 |
| --- | --- | --- |
| `TimeSleep` | `time` | 固定时长等待 |
| `RandomSleep` | `start`, `end` | 随机时长等待 |
| `Range` | `targetEntityTag`, `radius` | 判断目标实体是否进入范围 |
| `MoveTo` | `x`, `y`, `targetTag`, `stopDistance` | 沿当前地图导航网格移动 |

## 13. Scene2D UI 与库存

### 13.1 ECS UI

UI 类继承 `BaseEcsUI`。它本质上是 `Table`，并提供 `world`、`tagManager`、`assetSystem`、`eventSystem` 和 `skin`：

```java
public class HudTable extends BaseEcsUI {
    public HudTable(World world) {
        super(world);
        add(new Label("HUD", skin));
    }
}
```

通过事件注册和控制 UI：

```java
UIEvent register = new UIEvent(UIEvent.REGISTER);
register.table = new HudTable(world);
events.dispatch(register);

UIEvent only = new UIEvent(UIEvent.ONLY_SHOW);
only.uiClass = HudTable.class;
events.dispatch(only);
```

`RenderUISystem` 以 Table 的具体 `Class` 为键，同一类只能注册一个实例。`GET_TABLE` 派发后从 `event.table` 读取结果。

`SHOW/HIDE/ONLY_SHOW`对缺失类型或未注册页面统一记录日志并保持现状，`ONLY_SHOW`先确认目标存在，不误隐藏其它页面。关闭世界后忽略迟到事件，`GET_TABLE`返回null；`act()`中关闭世界后不会再绘制已释放的舞台。会释放世界的按钮仍应延迟到事件结束执行；此保护不替代宿主的安全切屏约定。

`UIStage` 是使用 Worldloom UI 尺寸和 FitViewport 的独立 Stage，可为特殊页面传入私有 zoom。主 ECS UI 则由 `RenderUISystem` 的 `ExtendViewport` 管理。

4.5.2 起，`RenderUISystem` 随 `engine.resize(width, height)` 更新投影，世界销毁时自动注销输入并释放自有 Stage/Batch。Skin、TiledMap 和源 Texture 仍由应用资源管理器持有，必须在所有引擎和页面释放后才销毁共享资源。

### 13.2 库存网格

相关类：

- `SlotDatum`：物品 ID、堆叠数量、最大堆叠、类型及实体镜像等纯格子数据，不缓存图标资源。
- `ItemSlot`：单个可选中、可禁用的格子 Actor。
- `ItemSlotGrid`：二维格子、拖放、合并、交换、来源限制和所有者管理。

`ItemSlot.getAmount()`返回绑定数据中的实际数量（单件隐藏数字时仍返回1）；`setBackground(drawable)`仅覆盖当前格子的常态背景，不修改Skin中共享样式，悬停/按下等状态仍使用原样式。

```java
DragAndDrop dragAndDrop = new DragAndDrop();
ItemSlotGrid grid = new ItemSlotGrid(world, dragAndDrop, "default-slot");
grid.setOwner(playerId);
grid.setSlotData(slotRows);
grid.rebuild();
```

常用扩展点：

- `resolveIcon`：定制当前物品的显示图标，不改变库存数据。
- `onDragStart`：定制拖动载荷。
- `onDrop`：定制格子接收行为，默认同物品合并、不同物品交换。
- `onDragStop`：处理拖到空白处。
- `addBlockedSourceType`：拒绝来自某类库存视图的物品。
- `setCanDragStop(false)`：禁止丢到空白处。
- `setSelectOnly`：单选某格。

调用 `setSlotData` 后必须调用 `rebuild()` 才会生成格子 Actor。

`rebuild()` 会注销本视图旧格子的拖拽 Source/Target，不影响共用同一 `DragAndDrop` 的其他库存。自定义空间布局重写 `rebuild()` 时，先调用受保护的 `clearSlots()`，再生成布局并逐格 `enableDrag(slot)`；同一个格子重复启用不会重复注册。允许空网格和不等长行。4.22.0起，图标由显示层解析：覆写`ItemSlotGrid.resolveIcon(SlotDatum)`可接入游戏物品目录或动态画像；自定义格子先`setInvUI(this)`再绑定数据。独立格子可调用`slot.setSlotDatum(datum, drawable)`直接绑定已经解析的图标，null会隐藏旧图。默认显示适配器仍从Tiled源对象取图。`SlotDatum.getDrawable()`仅保留为弃用兼容入口，正式格子不调用它，数据对象不持有Drawable/纹理。解析在绑定/刷新数据时执行，不在draw中执行；源纹理由资源管理器持有。

4.19.4起，`onDragStart`拒绝空格/禁用格，并将`DragItem(grid,row,column)`放入Payload.object。拖放及外部丢弃通过`ItemSlotGrid.sourceSlot(source,payload)`读取来源，不从事件目标的父节点推测格子；旧的ItemSlot来源在未提供明确载荷时仍兼容。自定义Source可以使用其它Actor并携带同样的DragItem；未知来源被拒绝，不会强转崩溃。分页未创建的行/格和越界`getSlot`返回null，`setSelectOnly`跳过空行/格。

格子可用 `slot.addAcceptType(ItemType.SWORD)` 限定物品类型。类型列表为空或未设置时接受所有类型；
交换物品时会同时校验目标格和来源格，避免从装备栏拖向背包时把不兼容的物品换回装备栏。
同类堆叠合并只检查接收方，满栈转为交换时仍检查双向类型。空来源、禁用格和无效拖放会被忽略。
这些校验也适用于直接调用 `merge` / `exchangeData`；自定义网格应通过这些方法更新数据。
`ItemSlotGridTest` 使用模拟格子执行真实转移逻辑，不创建 UI 后端或游戏窗口。

## 14. Ink 剧情、本地化与页面管理

### 14.1 Ink

所有 `.ink.json` 会被自动加载到 `StoryManager`：

```java
StoryManager.changeStory("intro");
Bag<String> lines = StoryManager.getLines();
StoryManager.Continue();
boolean finished = StoryManager.isFinished();
```

`getLines()` 会反复调用 Ink 的 `Continue()`，一次取完当前所有可继续文本，通常会停在选项或故事结束处。`StoryManager.Continue()` 只推进一次；不要在 `getLines()` 已经耗尽当前段落后无条件继续调用。使用前先通过 `changeStory` 选择已加载故事。

需要让地图实体持有剧情时，可在 Tiled 中挂载 `StoryComp` 并填写 `storyName`：

```java
StoryComp storyComp = entity.getComponent(StoryComp.class);
StoryManager.changeStory(storyComp.storyName);
```

`saveJson` 用于保存 Ink 运行状态，`startNode` 是首次进入剧本时的起始 knot 或 stitch，未填写时默认为 `start`。组件只保存通用剧本状态；语言后缀、剧情标签到游戏事件的转换以及对话 UI 均由游戏项目实现。

### 14.2 本地化

`BundleManager` 使用 LibGDX 原生 AssetManager：

```java
BundleManager.initialize(gdxAssetManager, "i18n/messages", "zh");
String title = BundleManager.get("menu.title");
BundleManager.changeLanguage("en");
```

`changeLanguage` 会卸载并同步重新加载 bundle，适合语言切换而非每帧调用。

### 14.3 Game 与 Screen 注册表

```java
GameManager.setCurrent(game);
Game current = GameManager.getCurrent();

ScreenManager.register(menuScreen);
Screen menu = ScreenManager.getScreen(MenuScreen.class);
GameManager.getCurrent().setScreen(menu);
```

4.23.0起，`GameManager.register(game)`替换同类型旧实例；当前应用若仍指向旧实例，会一并更新。宿主关闭时调用`GameManager.unregister(this)`，按实例身份注销且不会释放资源，旧实例迟到的注销不会移除新实例。注册/切换/注销在宿主主线程执行。

`ScreenManager` 只负责按类保存和查找 Screen，不会自动执行 `Game.setScreen`。

## 15. 存档、读档与多地图切换

4.5.2 缓存组件序列化/恢复字段元数据，保留继承字段、枚举与实体引用规则；缓存仅持有 Class/Field，不持有 World 或实体。`MapManager.getMapObject` 使用加载时的对象编号索引，返回源对象；加载后不要修改源地图对象的编号或直接向对象层增删对象，动态实体仍通过 ECS 创建。

### 15.1 数据模型

一次游戏会话由单例 `GameSnapshotManager` 持有：

```text
GameSnapshot
├── saveFormatVersion               独立存档格式版本
├── curtMap                         当前地图
├── entityData[mapName]             每张地图的实体快照
└── systemProps[systemClassName]    可序列化系统属性
```

新游戏并不是只创建当前地图。`startNewGame(initialMap)` 会从 `MapManager` 的初始模板复制所有地图的 `EntityData`，因此尚未进入的地图也有独立初始状态。整图模板仍通过JSON往返产生独立镜像，与存档保持同一加载来源；单个模板实例化另用`copyEntityDatum`隔离可变字段。

### 15.2 保存

```java
String json = engine.createSaveJson();
```

`createSaveJson` 会先：

1. 捕获当前ECS的可保存实体。单地图模式覆盖`entityData[currentMap]`；常驻模式按`MapMembership.mapId`分组覆盖所有配置的正式地图。
2. 常驻模式连空地图也覆盖，防止已删除实体被旧镜像恢复；缺失或非法地图归属直接报错。模板图不作为运行地图捕获。
3. 采集所有 `@SerializeSystem` 系统中的 `@SerializeParam` 公共字段。
4. 序列化完整 `GameSnapshot`。

仅调用 `getSaveJson()` 不会先捕获运行时变化；正常保存应使用 `createSaveJson(world)`。

### 15.3 读档

```java
Worldloom.loadGame(json);
WorldloomEngine engine = Worldloom.engineBuilder()
    .addModule(new GameModule())
    .build();
```

读档的正确含义是“先用 JSON 替换会话状态，再创建新的 ECS World”。不要先创建 World 再调用 `loadSaveJson`，否则地图系统已经按旧状态初始化。

当前版本的存档与实体恢复契约：

- `Pos` 优先使用镜像中明确提供的 `x/y`，缺少某一轴时才回退到 Tiled 坐标。这也适用于运行时修改过坐标的地图模板、掉落物和预制体；零坐标有效。
- `B2dBody.angle` 保存物理角度（弧度），重建 Body 时恢复。旧存档缺少角度时仍为零。
- `User.id` / `Owner.id` 使用 `@SerializeParam @EntityReference`。批量重建先分配所有实体 ID 和 Tag，再把存档引用映射为新 ID，因此支持指向列表后方实体的引用。无法恢复的引用设为 `-1`，不会误指向复用了旧 ID 的实体。
- 引用属性还保存可选的 `entityReferenceTag`，用于恢复指向 Portal 携带实体的引用。旧存档没有该 Tag 时仅能恢复同一批次内的引用；跨地图遗留引用需由游戏按业务身份迁移。自定义整数实体引用也可使用此注解，其他整数属性不受影响。
- `EntitySerializer.buildEntity` / `buildEntities` 不再覆盖输入快照的 `entityId`。单个模板实例化保留调用方提供的运行时引用；完整快照的引用重映射应使用 `buildEntities`。
- `EntitySerializer.copyEntityDatum(template)` 返回独立镜像，修改坐标或实例属性前先复制；`copyComponentMirror(component)` 用于复制单个组件。复制保留地图来源和实体引用标签，隔离库存格子、嵌套Array及颜色等可变数据；常用类型直接复制，其余DTO沿用JSON序列化契约，不支持运行资源或循环引用。
- `GameSnapshotManager.getTemplate(mapName, name)`及`getTemplate(mapName, component, property, intValue)`只查询`MapRole.TEMPLATE`图，按名称或组件整数字段建立会话索引，重复键保留首个模板、未找到返回null。返回值只读，实例化前仍需复制。切换快照、替换模板列表或改变列表长度自动失效；工具原位改名称/索引字段后调用`invalidateTemplates(mapName)`，不将运行实体作为模板缓存。
- 世界快照捕获及实体恢复同样隔离可变数据：捕获后的镜像不随当前库存继续变化，多次生成也不会共享模板的集合。模板读取接口返回的数据仍应视为只读，不能先修改模板再调用buildEntity。
- 状态机恢复只设置当前状态，不自动调用 `enter`。需要恢复的 UI、相机、输入或物理激活状态应由游戏在所有实体构建完成后协调，避免对尚未初始化的其他组件产生依赖。

`FixtureGeometry.overlaps(fixture, rectangle)`精确检查圆、凸多边形、边及闭合/开放链；矩形使用Box2D世界单位，传感器等业务过滤由调用方处理。圆相切不算相交，多边形及线段接触边界算相交，保持原有LibGDX判定。导航继续在调用前施加面形状格网内缩容差并换算物理单位；底层共用几何，业务容差留在调用方，不额外创建策略类型。

`B2dBody.getContactFixtures` 只返回实际接触；Box2D broadphase 保留的近邻候选不算交互接触。引擎物理世界由 `DefContactListener` 在 begin/end 回调中维护各夹具的接触索引，查询不再扫描整图 Contact，也不保留原生 Contact；同一对链条夹具的多个接触按计数合并。销毁夹具、停用刚体与跨图迁移沿用 Box2D 的结束回调解除引用，退出世界后清空索引。不要替换引擎世界的 ContactListener；业务仍通过夹具的 `DefFixData.listener` 接入。独立创建、未交给 B2dSystem 管理的世界保留即时扫描行为。

引擎检查使用`./gradlew.bat build`；涉及实体恢复时另外验证真实镜像的保存/恢复、引用重映射及Box2D生命周期。编译和数据检查不能替代游戏内验收，不把不存在的恢复测试当作验证证据。

### 15.4 保存自定义系统字段

```java
@SerializeSystem
public class QuestSystem extends BaseSystem {
    @SerializeParam
    public int chapter;

    @Override
    protected void processSystem() {}
}
```

`SysRestoreSystem` 在 World 初始化阶段按系统完整类名恢复字段。Worldloom 4.0.0 会自动把旧存档中的 `org.ltae.*` 类型名迁移为 `org.worldloom.*`；其他系统改名仍需要新增迁移规则。字段类型和字段名同样属于存档格式。

### 15.5 Portal 切图

在 Tiled 实体上挂载 `Portal`：

- `targetMap`：目标地图名，必须与 MapManager 使用的地图名一致。
- `targetPosEntity`：目标地图内作为出生点的实体 Tag。

触发传送：

```java
Portal portal = world.getMapper(Portal.class).get(portalEntityId);
int[] carried = {playerId, companionId};
portal.teleport(carried, playerId, true);
```

Portal根据运行模式采用不同事务，不应混用两种生命周期：

| 模式 | 实体与物理 | `switchMap` 的含义 |
| --- | --- | --- |
| 常驻地图（Island当前使用） | 正式地图的ECS实体一直保留；每图独立Box2D World，跨图迁移只替换迁移实体的Body，同图移动保留Body | true迁移后切换观察图/渲染及相机；false仅迁移实体，后台继续按配置更新 |
| 单地图 | 先捕获来源图快照；true保留携带实体、删除其余运行实体并构建目标图；false把携带实体数据移入目标快照并删除其运行实体 | true切换当前地图；false仍观察来源图，目标数据等待该图加载 |

常驻Portal在所有物理World解锁的安全点执行：先查目标图本地落脚Tag，预检整组实体、名称冲突、坐标与落点，准备目标Body，全部成功后再提交归属/位置/物理迁移，必要时切换观察图。准备失败释放暂存资源、保留来源状态；落脚Tag不存在时记录错误并取消。`MapAttachment`附属实体随宿主迁移，普通资产`Owner`不自动带走。地图迁移保留ECS身份，运行期ID仍不能当成存档稳定身份；详情见§24。

单地图模式同图传送只改变携带实体位置；目标快照由`GameSnapshotManager.getEntityData(targetMap)`提供。需要随行的实体必须明确传入`entityIds`，`playerEntityId`用于切图后相机；实体应有`Pos`，有`B2dBody`时同步物理位置。游戏不要自行拼接删除/重建步骤。

## 16. Worldloom 安装的系统

正常设计下，引擎负责以下系统，游戏项目不要重复注册：

| 阶段 | 系统 |
| --- | --- |
| 基础设施 | `EventSystem`, `AssetSystem`, `TiledMapSystem`, `B2dSystem` |
| 游戏逻辑 | `InputProcessSystem`, `OnInteractSystem`, `MapTransitionSystem`, `PosFollowBodySystem`, `BTreeSystem`, `StateSystem`, `CameraSystem`, `AudioSystem`, `KeyframeShapeSystem`, `TileAnimSystem`, `SliceSystem`, `LayerSamplingSystem`, `ZIndexSystem` |
| 光影 | `DynamicAmbientLight`, `DynamicSunLight`, `TopDownShadowSystem`, `PointLightSystem`, `LightSystem`, `LightBeamSystem`, `TopDownPointLightRenderSystem` |
| 渲染 | `RenderTiledSystem`, `ShaderTileLayerRenderSystem`, `RenderBatchingSystem`, `RenderFrameSystem`, `RenderPhysicsSystem` |
| 恢复与 UI | `SysRestoreSystem`, `EntityFactory`, `RenderUISystem` |

同时依赖：

- `ExtendedComponentMapperPlugin`
- `ProfilerPlugin` 默认按 P 依次打开半屏、全屏、关闭系统耗时面板。构造失败清理保留插件的调用策略，启用采样后可查看帧与各系统耗时。
- `TagManager`
- `PlayerManager`
- `TeamManager`
- `EntityLinkManager`
- `WorldSerializationManager`

## 17. 实用工具与底层入口

4.5.2 的生命周期与热路径约定：

- `ScreenManager.disposeAll()`：应用退出时释放所有注册页面并清表，某页抛异常仍继续释放其余页面；页面自己的 `dispose()` 应幂等。LibGDX `Game.dispose()` 仅调用当前页面 `hide()`，不能替代本方法。
- 地图渲染器在切图时复用同一个 Batch，世界销毁时统一释放，业务系统不能另行 dispose 这个共享 Batch。
- `LayerSampling` 实现 `Disposable`；重新加载、实体删除及世界销毁会释放自有采样FBO。直接调用 `SamplingUtils.samplingLayer(...)` 的调用者需在用完后执行 `SamplingUtils.getInstance().release(region)`；所有世界关闭后调用 `SamplingUtils.disposeInstance()` 释放工具批次与残余结果。源图层贴图不受影响，以上操作均在渲染线程执行。
- 动画帧碰撞体仅在动作、帧号、翻转、身体/形状集合替换或动作重启时重建；同一帧保留接触。玩法不能依赖每个游戏帧销毁夹具制造重复 `beginContact`；伤害间隔由业务系统管理。重载形状时替换 `keyframeFixSetups` 集合，不原位修改已有定义。
- Z 排序保留完整浮点深度差，避免小于1的差值被当成相等。可见候选和深度逐帧采样，只有集合或深度变化时重新排序；每项深度只取一次，同深度保留注册顺序。切图、任务移除/重注册与组件替换自动重读，无需宿主标脏。

- `JsonManager`：统一的 LibGDX JSON 对象映射。`toJson` / `fromJson` / `getJson` 沿用主线程存档序列化策略，保留多态类型信息。4.7.0新增`readConfig(ConfigData.class, file)`和`readConfig(ConfigData.class, text)`：将配置直接映射为字段明确、可无参构造的DTO，拒绝未知字段、空根节点及多态类型元信息；文件按UTF-8读取，错误包含文件路径。4.23.0起，数值字段必须使用JSON数字，布尔字段必须使用true/false；整数允许精确的`2.0`/`2e0`，但拒绝小数截断与byte/short/int/long溢出，float/double必须有限，基本类型不允许显式null。错误包含嵌套字段/数组下标。配置解析器按线程复用且不对外暴露，与存档解析器隔离，避免配置规则/并发解析影响存档；字段范围、版本、唯一性和引用由业务加载后校验。字段名保持JSON契约，动态字典必须指定值类型，Java record先用DTO承接再转换。网络协议继续使用带协议白名单的专用编解码器。
- `SkinManager.getSkin(path)`：加载或获取 Scene2D Skin。
- `ShaderManager`：读取已加载的 vertex/fragment shader 文本。
- `ShapeUtils`：从 Tiled `MapObject` 创建 Box2D Shape，并支持水平翻转。
- `SamplingUtils`：把地图瓦片层渲染成纹理。
- `MapManager.getTiledMap(name)`：按地图名取 TiledMap。
- `MapManager.getMapObject(map, id)`：按来源地图和对象 ID 重新关联对象。
- `MapManager.getPhyLayer(map)`：取得配置的物理层。
- `EntityBuilder` / `EntitySerializer` / `EntityDeleter`：底层实体构建、快照和删除 API。业务代码优先使用事件或 `GameSnapshotManager`，避免绕过会话状态。
  `EntityDeleter`逐个释放Disposable组件；单个释放抛出RuntimeException时继续清理其它组件、稳定身份和标签并删除实体，最后记录错误，不向业务报告已提交删除失败。批量删除先固定编号快照，保留标签按整数值匹配，不受编号大于127影响。

`org.worldloom.script.Script` 当前是未接入运行时流程的预留类型，不应把它视为已经完成的脚本系统。

## 18. 已知限制与排查

### `WorldState is not initialized`

调用 `engineBuilder().build()` 前未执行 `Worldloom.startNewGame()` 或 `Worldloom.loadGame(json)`。

### 地图或实体层为空

确认资源已经 `update()` 到 100%，随后才调用 `Worldloom.initializeMaps()`；同时检查配置中的地图名和实体层名。

### 游戏侧反射类找不到

确认已调用 `Worldloom.setGameRootClass(MainGame.class)`，类位于该根包下，Tiled 中填写的是简单类名，并满足构造器约定。

### Tiled 组件没有生成

确认 `propertytypes.json` 中的类型名与 Java 组件简单类名完全一致。不要继续使用旧文档中的 `OnInteractive`、`BaseUI` 或 `LtaeBuilder`。

### 存档后字段丢失

只有公共且标注 `@SerializeParam` 的字段会保存。Body、Texture、监听器、状态机等运行时对象应由 `reload` 重建。

### 读档后实体 ID 改变

这是 Artemis 重建实体的正常结果。持久身份应使用 Tiled 来源信息、Tag 或游戏自己的稳定 ID。

### 无物理 Body 的实体读档后回到 Tiled 初始坐标

当前 `Pos.reload()` 无条件从原始 `MapObject` 重新设置 `x/y`。拥有 `B2dBody` 的实体会用快照坐标重建 Body，之后 `PosFollowBodySystem` 可把位置同步回来；只有 `Pos` 而没有 Body 的自由移动实体则会保留 Tiled 初始坐标。这是当前实现行为，需要保存此类实体位置时应先修正 `Pos.reload` 生命周期。

### 返回主菜单后再读档/新游戏，JVM 原生崩溃（Box2D 重复销毁）

现象：游戏中返回主菜单，再读档或点新游戏，进程直接退出（Windows 退出码 `-1073740791`），日志里出现 `hs_err_pid*.log`，调用栈为 `box2d.World.jniDispose` ← `B2dSystem.dispose` ← `WorldloomEngine.dispose`。

原因：同一个 `WorldloomEngine`（或其 Artemis `World`）被释放了两次。典型写法是菜单按钮里先 `world.dispose()`，之后游戏 Screen 的 `show()` 发现旧 `engine != null`，又调一次 `engine.dispose()`。Box2D 的原生 `World` 二次 `jniDispose` 不会抛 Java 异常，而是直接崩进程。

规避：
- 引擎生命周期只由持有它的 Screen 管理：提供一个 `releaseEngine()`，内部 `engine.dispose()` 后把 `engine`、`world`、`eventSystem` 等引用全部置空；UI 只调用它，不自行 `world.dispose()`。
- `show()` 与 `dispose()` 复用同一释放方法，保证幂等。
- 释放发生在按钮点击处理中时，同一事件的后续监听器（如统一加的点击声）还会运行，访问已置空的 `eventSystem` 会 NPE，使用前先判空。

### jar 中找不到资源

不要依赖 `FileHandle.list()`；检查资源模块是否正确生成并打包 `assets.txt`。

### 自动化验证范围

当前仓库包含环境光曲线与二维空间音频的自动化测试。版本升级后仍应在实际游戏项目中验证：新游戏、保存、读档、同图传送、跨图传送、携带实体、系统字段恢复、UI 输入链路以及真实音频后端播放。

## 19. 推荐的项目侧分层

为了避免存读档和切图逻辑再次分散，游戏项目建议保持以下边界：

- 菜单/存档 UI：只负责读取文件或字符串，并调用 `Worldloom.startNewGame()` / `Worldloom.loadGame(json)`。
- 游戏 Screen：只负责创建、驱动和销毁 `WorldloomEngine`，首次实体构建由引擎完成。
- 存档服务：只通过 `engine.createSaveJson()` 获取最新完整存档。
- 门、剧情和交互代码：只调用 `Portal.teleport(...)`，不自行拼接删除、建图、重建和相机步骤。
- 自定义组件：只声明可保存数据与 `reload` 生命周期，不直接管理整个 `GameSnapshot`。
- 自定义系统：需要跨存档的数据统一使用 `@SerializeSystem` + `@SerializeParam`。
- UI按玩法聚合面板、画布和本地表现，共用库存部件单独复用；页面只发送命令，不直接改正式库存。
- 命令通道负责身份/版本屏障、等待与回包，玩法执行器负责校验及事务；协作者不再各自创建网络通道或状态副本。
- ECS系统保留生命周期和权威入口；内部职责有独立状态边界时提取同包协作者，不为转发增加新的Manager层。组件/可序列化系统类名属于Tiled及存档契约，不能仅为目录整理随意改名。

这样，Tiled 负责静态初始定义，`GameSnapshotManager` 负责会话数据，`MapTransitionSystem` 负责切图事务，游戏层只负责触发流程和持久化 JSON。

## 20. 声音系统

Worldloom 使用 LibGDX 原生音频后端，并通过现有 `EventSystem` 接收播放与控制消息。短音效使用内存中的 `Sound`，长音乐使用流式 `Music`。声音资源属于游戏内容，应放在游戏项目而不是 Worldloom：

```text
assets/audio/sounds/   短音效、循环环境声，可并发播放
assets/audio/music/    背景音乐、较长音轨，流式播放
```

`AssetManager.loadAssets()` 会根据目录决定相同扩展名的加载类型，支持 `.ogg`、`.wav` 和 `.mp3`。推荐使用 OGG。资源必须出现在游戏生成的 `assets.txt` 中。

播放事件只需要传入对应目录下的相对名称，并可省略默认的 `.ogg` 后缀。例如 `playSound("ui/click")` 对应 `audio/sounds/ui/click.ogg`，`playMusic("island_day")` 对应 `audio/music/island_day.ogg`。传入 `.wav`、`.mp3` 或完整标准路径时会原样保留；声音事件传入音乐目录或音乐事件传入声音目录会立即报错。

声音系统由 Worldloom 自动注册，游戏项目不要手动添加 `AudioSystem`。可在构建引擎时覆盖默认配置：

```java
AudioConfig audioConfig = new AudioConfig()
    .setMasterVolume(0.9f)
    .setBusVolume(AudioBus.MUSIC, 0.7f)
    .setMaxSoundInstances(48)
    .setMaxInstancesPerSound(6)
    .setDefaultMinDistance(32f)
    .setDefaultMaxDistance(480f)
    .setDefaultRolloff(1f)
    .setDefaultPanningStrength(1f);

WorldloomEngine engine = Worldloom.engineBuilder()
    .configureAudio(audioConfig)
    .addModule(new GameModule())
    .build();
```

### 20.1 播放音效和音乐

```java
EventSystem events = world.getSystem(EventSystem.class);

// 普通 UI 音效，不计算空间位置
events.dispatch(AudioEvent.playSound("ui/click")
    .bus(AudioBus.UI));

// 世界音效：监听者左侧为左声道，右侧为右声道，并按距离衰减
AudioEvent footstep = AudioEvent.playSound(
        "world/footstep_grass")
    .at(x, y)
    .distances(24f, 300f)
    .rolloff(1.2f)
    .volume(0.8f)
    .pitch(1f);
events.dispatch(footstep);

// 循环声源跟随实体，系统每帧读取该实体的 Pos
AudioEvent campfire = AudioEvent.playSound(
        "world/fire_loop")
    .bus(AudioBus.AMBIENT)
    .loop()
    .follow(campfireEntityId)
    .distances(32f, 420f);
events.dispatch(campfire);
long campfireHandle = campfire.handle;

// 背景音乐；switchMusic 会让旧音乐淡出、新音乐淡入
events.dispatch(AudioEvent.switchMusic(
    "island_day", 1.5f).loop().volume(0.7f));

// 非无缝音轨：播放结束后静音 5 秒，再次淡入播放
events.dispatch(AudioEvent.switchMusic(
    "town_theme.mp3", 1.5f).loop(5f).volume(0.7f));
```

`dispatch` 是同步的，播放成功后句柄写入同一个事件的 `handle`。加载失败时句柄保持 `-1`，并由 `AudioSystem` 记录英文错误日志。

`loop()` 使用底层音乐的原生无间隔循环，适合已经制作成无缝首尾的音轨。`loop(intervalSeconds)` 会等待音轨自然结束，再经过指定的静音间隔重新播放；已经配置的淡入时间会应用到每次重新播放。间隔等待期间，暂停实例或音乐总线也会暂停倒计时。

### 20.2 控制播放实例

```java
events.dispatch(AudioEvent.pause(campfireHandle));
events.dispatch(AudioEvent.resume(campfireHandle));
events.dispatch(AudioEvent.move(campfireHandle, newX, newY));
events.dispatch(AudioEvent.fade(campfireHandle, 0f, 0.8f));
events.dispatch(AudioEvent.stop(campfireHandle));
```

总线可统一控制同类声音：

```java
events.dispatch(AudioEvent.setMasterVolume(0.8f));
events.dispatch(AudioEvent.setBusVolume(AudioBus.MUSIC, 0.5f));
events.dispatch(AudioEvent.pauseBus(AudioBus.SFX));
events.dispatch(AudioEvent.resumeBus(AudioBus.SFX));
events.dispatch(AudioEvent.stopBus(AudioBus.AMBIENT));
```

### 20.3 监听者与二维立体声

默认监听者是 `CameraSystem` 摄像机中心，适合摄像机跟随玩家的常规场景。也可以让监听者直接跟随带有 `Pos` 的实体，或设为固定坐标：

```java
events.dispatch(AudioEvent.followListener(playerEntityId));
events.dispatch(AudioEvent.listenerAt(x, y));
events.dispatch(AudioEvent.useCameraListener());
```

`AudioEvent.at/listenerAt`、实体`Pos`和声音距离参数统一使用源像素单位；相机监听自动将世界相机坐标除以`worldScale`。正常Builder会自动传入比例；手动安装时使用`new AudioSystem(config, worldScale)`，旧构造器默认比例1。

空间声音按声源与监听者的距离计算音量衰减，并按水平相对位置计算 `pan`。这属于俯视角 2D 立体声，不是带耳廓、遮挡和混响模拟的 HRTF。瞬时音效在触发时取得位置；使用 `.follow(entityId)` 的声音会持续更新，实体被删除后循环声音会自动停止。

`minDistance` 内保持完整音量，`maxDistance` 外静音，二者之间按 `rolloff` 衰减。`panningStrength` 为 `0` 时关闭左右声像，默认值 `1`。

### 20.4 使用边界

- 4.25.3起，最终音量与声像未变时不重复调用音频后端；缓存只在后端提交成功后推进。句柄/总线恢复及间隔循环重新播放会强制刷新，地图静音、距离变化、淡入淡出和音量设置仍按实际结果及时生效，不改变播放时钟。
- 停止音频及释放世界时，单个后端的停止异常会记录英文日志，仍清理句柄索引并继续停止其它实例；共享音频资源由资源管理器最后释放。
- 同一个 `Sound` 可以并发播放，系统会限制全局实例数和同资源实例数，超出时停止最早实例。
- `Music` 是单个流式播放器，适合背景音乐，不适合同一资源的并发复音。需要空间复音的长循环环境声可酌情作为 `Sound` 加载。
- `Sound` 后端没有完成回调。一次性音效的句柄会在配置的跟踪时间后清理，但声音本身由 LibGDX 正常播放。
- 音频偏好设置可直接转换成 master 与各总线音量事件，不需要业务系统持有 LibGDX 音频对象。

### 20.5 常驻地图的声音归属

实体世界音效优先使用 `.follow(entityId)`：声音系统会同时跟随实体坐标与当前地图，离开观察图时静音，返回后仍可继续循环。源实体销毁时，循环声音和音乐停止；一次音效保留最后坐标与地图，正常播放并按跟踪时间回收。全局UI点击与背景音乐不指定地图，保留原有行为。

固定坐标音源应显式指定地图，不能只用两个坐标区分不同地图：

```java
events.dispatch(AudioEvent.playSound("world/water_splash")
    .at(x, y)
    .map("island")
    .distances(16f, 240f));
events.dispatch(AudioEvent.move(handle, newX, newY).map("island"));
```

`map(mapId)` 不创建地图、不切换玩家视图，也不影响世界逻辑，只限制声音可在哪张观察图听到。固定声音未指定地图时保留旧式全局语义，因此后台地图发声的游戏代码必须指定所属图，或改用实体跟随。

## 21. 寻路与行为树移动

`NavigationSystem` 使用 gdx-ai 的八方向 A*。地图只提供导航网格范围和瓦片尺寸，
障碍直接读取当前 Box2D 世界中非传感器的静态 Fixture，因此瓦片碰撞、建筑实体和
其他静态形状共用同一份物理结果。地图切换后会自动丢弃旧图缓存；A* 只在发起请求时
运行，不会每帧重新计算。

### 21.1 配置道路偏好

可以为每张地图指定一个道路瓦片层。道路不是可通行边界：整个地图仍然可以行走，
Box2D Fixture仍然是硬障碍，道路格只拥有更低的寻路代价，使角色在合理距离内优先
绕行道路而不是穿过草地：

```java
WorldloomConfig.builder()
    .navigationRoadLayer("island", "ROAD")
    .navigationCosts(1f, 4f);
```

`navigationCosts`依次接收道路代价与非道路代价，必须满足
`0 < roadCost <= offRoadCost`。道路层可以隐藏；格子内存在任意瓦片即视为道路。
没有配置道路层的地图保持普通等权寻路。

### 21.2 在 Tiled 中配置可寻路角色

需要寻路的角色必须同时具有：

- `Pos`：保存角色的Tiled像素坐标。使用默认自动组件配置时不需要手动添加。
- `B2dBody`：提供实际移动和碰撞；NPC通常使用 `DynamicBody` 并开启固定旋转。

挂载步骤：

1. 确认Tiled项目导入的是Island中的 `assets/tiled/propertytypes.json`。
2. 在地图的实体对象层中选中需要寻路的角色对象。
3. 给对象挂载 `BTree`，并在行为树中使用 `MoveTo`。
4. 确认对象同时挂有 `B2dBody`，并且角色使用的瓦片已经定义所需Fixture。
5. 保存地图。无需在Island中注册 `NavigationSystem`，引擎会按固定顺序自动安装。

`NavigationAgent` 会在第一次寻路时自动创建，默认参数为：

- `speed`：移动速度，单位为 Tiled 像素/秒。
- `radius`：实体中心需要与障碍保持的净空，单位为 Tiled 像素。
- `waypointTolerance`：到达中间路径点的容差，单位为 Tiled 像素。

`radius`应参考角色脚底碰撞体的水平半径，而不是整张角色纹理的宽度。例如角色纹理宽
32px，但脚底Fixture只有8px宽时，`radius`可先设置为 `4`。数值过大会使角色无法通过
窄路，设置为 `0` 则只按导航格中心判断障碍。Island当前角色移动速度约为25时，可先使用：

```text
speed: 25
radius: 4
waypointTolerance: 1
```

游戏代码也可以先取得或创建 `NavigationAgent` 调整这些参数；普通行为树角色无需处理。

### 21.3 通过代码发起寻路

引擎已经按固定顺序安装 `NavigationSystem`，游戏项目不需要再次注册。业务代码可直接发起导航：

```java
NavigationSystem navigation = world.getSystem(NavigationSystem.class);
int requestId = navigation.navigate(npcEntityId, targetX, targetY, 4f);
NavigationStatus status = navigation.getStatus(npcEntityId, requestId);
navigation.cancel(npcEntityId);
```

第四个参数是允许停止的目标距离。每个请求都有独立编号；若同一实体收到新请求，旧编号查询时会返回 `FAILED`，避免旧任务误判新路径的结果。

目标坐标必须为有限数，停止距离必须为有限非负数；非法调用在改变已有请求前抛出`IllegalArgumentException`。导航组件的速度、半径、容差及当前位置在规划和移动前重新校验，非法时停止并标记`FAILED`。网格工厂同样校验瓦片尺寸、净空及道路权重；`getNodeAt(NaN, y)`等非有限坐标返回null，不映射到原点。

### 21.4 通过行为树发起寻路

要让角色由行为树控制，还需要在同一个Tiled对象上添加 `BTree`，并把 `treeName` 设置为
行为树文件名（不包含 `.tree` 后缀）。该 `.tree` 文件必须位于游戏资源目录并进入
`assets.txt`，以便Worldloom资源管理器自动加载。

行为树可使用内置 `MoveTo` 叶节点。使用坐标目标：

```text
import moveTo:"org.worldloom.ai.MoveTo"

root
  moveTo x:320 y:240 stopDistance:2
```

或者使用实体 Tag，非空的 `targetTag` 优先于 `x/y`：

```text
import moveTo:"org.worldloom.ai.MoveTo"

root
  moveTo targetTag:"PLAYER" stopDistance:24
```

目标 Tag 在任务开始时解析，本版本不持续追踪移动目标。无路径、目标越界、目标位于障碍格或缺少必要组件时任务返回 `FAILED`；到达返回 `SUCCEEDED`，其余时间返回 `RUNNING`。任务被行为树中断时会取消导航并停止实体。

### 21.5 使用边界

当前实现只负责已加载地图内的静态 Box2D 障碍。传感器和动态 Body 不会固化进导航图，
动态实体之间仍由 Box2D 碰撞处理，导航请求和缓存按实体所属地图隔离。

`B2dBody`创建、删除、重载、移动、翻转、动画夹具变更和跨图迁移静态非传感器碰撞时，
自动失效受影响地图的导航缓存；瓦片碰撞增删也使用同一入口。正常角色移动和纯交互传感器不触发重建。
正在移动的实体在下次导航更新时复用原请求编号和目标重新规划，无法到达时停止并返回`FAILED`。
多次变更合并为下次请求/更新时按地图及净空半径重建一次，未改变的地图继续复用缓存。

若业务绕过`B2dBody`直接编辑原生Box2D静态夹具（包括active/type变化），编辑完成后调用
`world.getSystem(B2dSystem.class).staticGeometryChanged(physicsWorld)`，使导航和业务几何缓存共同失效。
`getStaticGeometryRevision(mapId)`返回当前图的静态几何版本；业务保存采样时的版本，下次查询发现变化再重建，无需枚举全部Body。版本仅在当前世界有效，不写入存档；动态人物移动不递增。静态纯传感器同样递增几何版本，但不重建导航；原生仅编辑传感器时可调用`staticGeometryChanged(physicsWorld, false)`。单独调用`NavigationSystem.invalidate(mapId)`只清导航，不代表世界几何已改变。只应在主线程物理世界解锁时编辑。

`getSolidGeometryRevision(mapId)`仅随非传感器静态障碍变化递增，可用于只依赖导航几何的缓存。对有特殊业务含义的传感器仍需实时查询或使用完整几何版本。动画夹具仅在实际移除或新增时通知变化。`NavigationGrid`构造时保留障碍及权重数组，`isBlocked(column,row)`直接查询，节点与八方向相邻连接在实际使用时延迟建立并缓存，按需复用原索引、权重和禁止穿角规则。

## 22. Debuff系统

Worldloom只管理Debuff名称、剩余时间和通用生命周期，不包含扣血、减速、动画或
粒子等游戏规则。持续时间、周期和具体行为全部由游戏项目中的Debuff实现决定；
同名效果再次添加时会刷新持续时间。

引擎会按固定顺序安装 `DebuffSystem`，游戏项目不需要重复注册。施加效果时发送事件：

```java
eventSystem.dispatch(DebuffEvent.add(entityId, "poison"));
```

移除一个效果或清空实体全部效果：

```java
eventSystem.dispatch(DebuffEvent.remove(entityId, "poison"));
eventSystem.dispatch(DebuffEvent.clear(entityId));
```

游戏项目通过实现 `DebuffHandler` 定义效果：

```java
public final class PoisonHandler implements DebuffHandler {
    @Override
    public float getDuration() {
        return 10f;
    }

    @Override
    public float getTickInterval() {
        return 1f;
    }

    @Override
    public void onTick(DebuffContext context) {
        // 在游戏项目中查找自己的生命组件并扣除伤害
    }
}
```

在游戏系统初始化时注册：

```java
world.getSystem(DebuffSystem.class)
    .registerHandler("poison", new PoisonHandler());
```

可用回调包括首次生效 `onApplied`、重复添加 `onRefreshed`、逐帧更新 `onUpdate`、
周期触发 `onTick` 和结束清理 `onRemoved`。`Debuffs.effects` 只保存当前效果的字符串
名称；计时状态只存在于 `DebuffSystem` 内存中，不写入存档。读档或重新创建实体后，
效果会按照自身定义的完整持续时间重新开始。
通过事件动态添加时，实体不需要预先在Tiled中挂 `Debuffs`，系统会自动创建。

## 23. 从 LTAE 3.8.2.37 迁移

Worldloom 4.0.0 是一次破坏性升级，旧版本和旧 Git 标签继续保留。迁移时需要同时完成以下修改：

1. 依赖改为 `com.github.IteratingSystem:worldloom:4.0.0`。
2. Java 包从 `org.ltae` 改为 `org.worldloom`。
3. 用 `WorldloomConfig` 和 `Worldloom.configure(...)` 替换静态 `LtaePluginRule`。
4. 资源完成后调用 `Worldloom.initializeMaps()`。
5. 用 `Worldloom.startNewGame()` 或 `Worldloom.loadGame(json)` 建立会话。
6. 用 `WorldloomEngine` 替代游戏项目直接创建 Artemis World。
7. 游戏业务系统通过 `WorldloomGameModule` 和 `EnginePhase` 注册。
8. Scene2D Skin 中的完整样式类名同步改为 `org.worldloom.*`。

Tiled 中使用的组件简单名称保持不变，不需要为了品牌迁移修改地图对象。旧存档中的 `org.ltae.*` 系统类名和字段类型会在读取时自动迁移，加载成功后再次保存即可写成当前格式。


## 24. 常驻多地图（4.9.0）

默认仍为原单图模式，初始化时先绑定当前Box2D世界再建立瓦片碰撞；无需为单场景项目额外启用常驻目录。需要所有场景正常更新时，在配置中显式列出正式地图（不要包含物品/预制体模板）：

```java
WorldloomConfig.builder()
    .initialMap("island")
    .residentMaps("island", "house")
    .entityLayer("island", "ENTITY")
    .entityLayer("house", "ENTITY")
    .physicsLayers("island", "SEA")
    .physicsLayers("house", "WALL")
    // 其余窗口、相机等配置沿用项目现有设置
    .build();
```

一个Artemis World容纳所有正式图实体，`EntityFactory.BUILD_ALL`统一分配全部实体、恢复字段/身份/跨图引用，再恢复资源，最后激活状态机。每图独立Box2D World和导航缓存，物理以同一个60Hz时钟及有界子步同步推进（见§9）；时钟、天气等全局系统只注册一次。`EnginePhase.PRE_PHYSICS`用于物理之前的全局决策，其它阶段保持原有顺序，不做离图补算。

- `MapMembership.mapId/localTag/mapEpoch`表示当前地图、地图内名称及跨图代数；`PersistentIdentity.entityKey`是存档和网络身份。原`fromMap/mapObjectId`仍是素材来源，不能改成目的地图。
- `MapIdentitySystem.resolve(key)`查稳定人物；`find(mapId, localTag)`查唯一局部锚点，重名有歧义返回-1；`sameMap(a,b)`用于空间行为预检。全局Tag仅为旧入口保留首个别名，不能用它定位不同房间的`PLAYER_POS`。
- 需要维护按地图分桶的玩法索引时，用`addListener(IntConsumer)`订阅实体身份/地图/局部名绑定变化，回调参数为运行期实体编号。通知同步发生在新绑定完整提交后；注销时`resolve(key)`已返回-1，重复refresh不通知，不回放已有实体。先枚举已有订阅建立索引，创建后新增玩法组件仍须显式登记；普通Pos/缩放/可见性变化继续在查询时读取。销毁玩法缓存时`removeListener`退订，不保存监听器或实体编号；回调可自行退订，异常记录后继续其它监听，不回滚身份。
- 动态生成调用`EntitySerializer.buildEntity(world, datum, mapId)`，分配新身份并清模板局部名称；网络/存档恢复单实体用`restoreEntity(world, datum, mapId)`保留身份。常驻模式禁止缺少出生地图的旧动态入口；不要用本机观察图代替生成物所属图。
- `B2dSystem.getWorld(mapId)`及`getWorldForEntity(id)`用于射线、查询和Joint；旧`box2DWorld`只是观察图适配。接触、AI范围、交互先限定实体地图，地图局部坐标不可直接跨图比较。
- `MapTransitionSystem.transfer(id, targetMap, x, y)`在世界解锁安全点预检落点、预建目标Body/Fixture，全部成功后才提交归属、Pos和Body，失败保持原位置。保留ECS实例、生命、库存、剧情和效果时钟，不调用整实体reload。`Portal.teleport`常驻分支排队解析目标图局部锚点；只有本机玩家请求才切观察图。
- 附属物明确挂`MapAttachment.ownerId`随宿主迁移；`Owner.id`仅表示资产归属，不能让房屋/船只跟随买家进屋。跨World Joint默认拒绝迁移。迁移不等同复活，业务系统监听Body替换时只能更新物理缓存，不能重置冷却/受伤状态。
- `observe(mapId, playerId)`只切本机视图及相机；`transferAuthoritative`供已验证的主机复制，跳过客户端动态落点碰撞差异但仍保留资源准备与归属校验，调用者负责应用主机mapEpoch。不要暴露给未经校验的客户端命令。
- 保存按MapMembership覆盖全图快照（包括空图），全图恢复后通过稳定key解析Owner/User等实体引用。正常切图不捕获离图镜像、不删除场景实体；退出会话统一释放各图物理与组件原生资源。

### 地图用途与表现过滤（4.10.0）

新项目或全图常驻项目推荐按用途推导目录，不再同时维护一份场景白名单：

```java
import org.worldloom.map.MapRole;

WorldloomConfig.builder()
    .initialMap("island")
    .residentMapsByRole()
    .entityLayer("island", "ENTITY")
    .entityLayer("house", "ENTITY")
    .entityLayer("items", "ENTITY")
    .entityLayer("prefab", "ENTITY")
    .mapRole("items", MapRole.TEMPLATE)
    .mapRole("prefab", MapRole.TEMPLATE)
    .physicsLayers("island", "SEA")
    .physicsLayers("house", "WALL")
    .build();
```

- 默认用途为`MapRole.WORLD`。开启`residentMapsByRole()`后，所有配置了实体层的WORLD图常驻；新增房间只维护实体层及所需物理/导航配置。用途在build时统一解析，不依赖配置调用顺序。
- TEMPLATE图仍由MapManager读取、保留原型并可从库存/预制件复制，**整张模板不生成ECS实体、不创建Box2D World、不参加世界存档捕获**，无需每个逻辑系统再查黑名单。模板数据仍随会话快照保留，避免丢失物品定义。
- 模板不能作为初始图、常驻成员、观察图、跨门目的地或物理/导航场景。EntityBuilder/EntitySerializer在创建资源前拒绝将模板作为运行归属；显式复制模板到WORLD图正常工作，`fromMap`仍可指向模板来源。
- 原`residentMaps(...)`及默认单图模式保留；同一Builder最后一次目录选择决定使用显式名单还是用途推导，显式名单也不能混入模板。`getMapRole(mapId)`查用途，`isResidentMap(mapId)`零分配查成员；仅遍历目录时用返回副本的`getResidentMaps()`。
- 纯表现逐实体系统可继承`ViewedMapIteratingSystem`，把本图更新放入`processViewed(id)`，离图需停用的资源放入`processOutsideView(id)`。原Artemis的`@All/@Exclude`或显式Aspect保持有效，final分派统一调用MapVisibility，不逐帧反射注解。LayerSamplingSystem和PointLightSystem已接入；灯光离图仍立即停用。
- 该基类只简化纯表现系统。生命、持续效果、AI、动画时钟继续继承普通ECS系统并全图更新；同图攻击/交互用`MapIdentitySystem.sameMap`，不能用观察图过滤替代。混合绘制队列、事件、固定坐标音源继续在各自边界调用MapVisibility。
- `MapIdentitySystem.getMapId(entityId)`统一归属解析：常驻缺归属立即报错，只有旧单图实体才回退观察图；避免业务系统各自复制回退逻辑。

物理生命周期：每图World和静态场景Body在切换观察图时保持原对象。同图`transfer`只改位置/清速度，保留原Body与Fixture；真正跨图时由于Box2D的Body不能移交World，只替换迁移实体的原生Body，ECS及业务组件不变。常驻模式拒绝旧`delAllCollider()`整图销毁入口，防止组件持有已销毁Body；瓦片碰撞显式编辑事件仍可按图重建静态层。

### 持续效果的保存边界

`DebuffSystem`保存稳定身份关联的效果DTO，包括名称、remaining、tickElapsed及data。恢复只调用`DebuffHandler.onRestored`重建临时修饰器，不重复`onApplied`。游戏可用`shouldUpdate(context)`禁止复制代理自行结算权威伤害；同一主机全部地图仍正常推进。周期处理每帧最多32次，剩余债务保留到后续帧，回调内治疗/清除不会继续触发已移除效果。

自定义系统需要边界快照时可实现`SystemSnapshotLifecycle`，在`beforeSnapshot()`刷新公开`@SerializeParam` DTO字段，`afterSnapshotRestore()`登记恢复工作；后者发生时实体可能尚未分配，需等加载屏障结束后再解析稳定身份。系统复杂集合优先用明确DTO/LibGDX Array，不能把Property.value往返后的未定型数组直接赋给Java数组字段。


JitPack通过仓库`jitpack.yml`显式运行`build publishToMavenLocal`，使用现有Maven publication，避免自动探测任务失败后向构建脚本注入重复publication。Wrapper下载超时为120秒，首次下载不依赖10秒内完成。

## 25. 地图区域对象层（4.11.0）

4.16.0新增`MapAreaSystem.shapes(mapId)`：按需收集指定运行地图中**所有对象层**的矩形、椭圆、胶囊与凹/凸多边形，递归保留组偏移和对象旋转，无需`areaLayers`登记。用`shapes(mapId).all()`遍历，再以`area.component(MyAreaConfig.class)`筛出挂载业务组件的对象；未挂组件不具有该业务含义。自动模式跳过瓦片对象、点/折线/文本及无面积标记，不创建ECS实体。索引随World缓存及释放，隐藏层也参与。直接处理离线地图可用`MapAreas.fromShapes(mapId, tiledMap)`。原`map(mapId)`的显式登记与严格验证契约保留，现有业务可按需选择。

业务通过应用配置明确登记区域层，与entityLayer/physicsLayers相同；不自动按名称扫描。AREA_xxx只是编辑命名建议，任意名称均可。同地图重复调用areaLayers会覆盖前值。

```java
WorldloomConfig.builder()
    .initialMap("island")
    .entityLayer("island", "ENTITY")
    .areaLayers("island", "AREA_BUILD", "AREA_NO_BUILD")
    .entityLayer("inside", "ENTITY")
    .areaLayers("inside", "ROOMS")
    .build();
```

Tiled里单独新建对象层，画矩形、多边形、圆/椭圆或胶囊形；不要把区域和ENTITY混在一层，也不要将区域层登记为物理层。引擎会拒绝这两种混用、缺层/重名层、瓦片/组图层及无面积的对象；点、折线、文本和瓦片对象不作为区域。嵌套组下的对象层同样可登记，但已登记层名必须在该地图内唯一。多边形使用不自交的简单多边形。

引擎自动安装随World管理的MapAreaSystem，在玩法初始化前构建静态索引。Tiled对象name作为名称标签，可以为空或重复；精确定位用地图+对象id。层和对象是否可见不影响查询，不创建ECS实体或Box2D对象，不逐帧更新，不将索引存入存档。重开世界会按当前地图资源重建；区域的权限/所有权、禁建优先级及玩法意义由业务维护。

```java
MapAreaSystem regions = world.getSystem(MapAreaSystem.class);
MapAreas areas = regions.map("inside"); // 指定地图，不读取相机/观察图
// 或 regions.forEntity(entityId)，按MapMembership实际归属定位
List<MapArea> rooms = areas.layer("ROOMS");
List<MapArea> tagged = areas.named("BEDROOM");
MapArea exact = areas.get(23); // 未找到返回null
boolean pointInside = areas.contains("ROOMS", pos.x, pos.y);
boolean wholeInside = areas.contains("ROOMS", objectBounds);
boolean touchesForbidden = areas.overlaps("AREA_NO_BUILD", objectBounds);
```

MapAreas/MapArea位于org.worldloom.map，MapAreaSystem位于org.worldloom.system。all/layer/named返回不可变集合；MapArea保留mapId、layerName、objectId、name，bounds()返回位置/尺寸副本。未登记图层和未登记区域的运行地图返回空查询；不回退其它地图，不因AREA前缀擅自读取。运行图限制遵循地图用途和常驻目录。

所有几何入口均使用与Pos一致的Y向上源像素；世界相机/物理坐标须先除以worldScale。复用TmxMapLoader已完成的Y翻转，补齐对象顺时针旋转及父组/本层偏移，不二次翻转。矩形/椭圆/胶囊按Tiled左上角为旋转轴；胶囊半径为短边的一半，长边决定中心线方向，等宽高时为圆。EcsMapLoader保留CapsuleMapObject身份并同步对象编号引用，避免LibGDX 1.14.2将其当矩形；4.11.1起同时保留延迟解析的对象属性引用。此支持用于区域查询，不新增胶囊Box2D夹具。支持旋转椭圆/胶囊精确查询和凹多边形完整包含，不能用AABB或仅四角判断替代。点在边界算包含，矩形完整包含允许贴边，相交查询将触边算相交；非有限或零面积查询返回false。

同层多个区域分别判断，完整矩形必须落在同一个区域内，不自动将相邻区域拼为许可范围。建议公共地图默认禁止建造，游戏PlacementSystem先查询允许区，再查禁建区和地面/碰撞/距离等条件；不要让引擎硬编码BUILD之类的业务含义。

4.15.0起，形状对象可以像实体对象一样挂载Tiled类属性，用`area.component(MyAreaConfig.class)`直接映射为独立配置组件，未挂载返回null。字段遵循`@SerializeParam`的标量/枚举契约，拒绝未知字段和实体引用；读取不创建ECS实体、不调用组件reload，运行态校验及计时由业务负责。类型默认值仍维护在propertytypes.json，地图加载器负责合并。返回对象可独立修改，不影响区域快照或后续读取。也可直接用`EntitySerializer.readComponent(type, mapProperties)`复用同一映射规则。

`area.area()`返回实际平方像素面积，支持旋转矩形、凹/凸多边形、椭圆及胶囊；适合按瓦片面积计算种群密度。形状几何和配置读取都不依赖建造、刷怪等业务。示例：`var config = area.component(AreaSpawn.class); if (config != null) { /* 交给游戏生成规则 */ }`。

## 26. 绘制基础资源与阴影内部职责（4.12.0）

动态纹理（4.21.0）：参与阴影的运行时纹理必须保留可读Pixmap，例如使用`new Texture(new PixmapTextureData(pixels, Pixmap.Format.RGBA8888, false, false, true))`，纹理及pixels由调用方共同持有并释放。改写或释放纹理前，在主线程调用`world.getSystem(TopDownShadowSystem.class).invalidateTexture(texture)`，同步移除该纹理的CPU轮廓和GPU投影网格，随后再释放纹理及Pixmap；该接口不释放调用方纹理。没有安装阴影系统时跳过通知。引擎遇到已释放的像素会使用切片回退，不能再读取原生悬空指针。

- `RenderResources.createScreenQuad()`创建位置2维+UV2维的全屏四边形，按`GL_TRIANGLE_FAN`绘制；`createSoftMask(size, solidRadius)`创建白色径向软遮罩，半径占比范围`[0,1)`。每次返回独立GL资源，创建方在GL线程使用并释放；工厂不缓存资源，不接管AssetManager纹理。
- `TopDownShadowSystem`保留ECS筛选、投影算法、绘制顺序与资源所有权；透明度扫描交给`OpaqueRegionCache`，连续太阳轮廓体交给`ShadowVolumeGeometry`。旧`SunShadowGeometry`保留公开API，但正式管线不再创建旧太阳阴影带Shader或Mesh。缓存保留区域范围（4.13.0起也缓存透明度与轮廓），`clear()`不释放共享纹理；投影数组由实例复用，只读且在下次计算前消费。
- 4.22.0起，内部按阶段拆为`ShadowView`（阴影相机纹素对齐、合成视口参数及GL纹理状态恢复）、`ShadowPointLights`（观察图灯光生命周期、逐灯绘制和异常后恢复）、`ShadowCompositePass`（日光普通混合、环境光后的点光加法合成）及`ShadowBuffers`（可重建FBO集合）。这些协作者均不接管共享纹理，Shader/Mesh/RayHandler仍由系统统一逆序释放；公开入口与阴影接收算法保持一致。
- 阴影固定资源按创建顺序登记、逆序释放；可重建FBO单独登记，初始化中断也能回收已成功创建的部分，重复释放不再销毁同一资源。纹理内容原位重载时需清空透明度缓存，普通切图复用缓存。


### 26.1 连续太阳投影体（4.13.0）

无需修改游戏组件或地图配置：太阳投影由平行切片改为精灵alpha轮廓挤出的闭合体。前后面继续采样精灵透明度，侧面沿不透明/透明交界生成并合并共线段，保留孔洞与分离部分；太阳接近0°/180°时也有连续侧面，避免切片退化产生的断条。仍输出原有深度和实体ID，地面与其它对象共用原接收Shader，不以整块矩形或地面贴片替代对象受影。

`OpaqueRegionCache.getVolume(region)`延迟返回纯CPU的`ShadowVolumeGeometry`；`vertices()`是只读约定的Position3+UV2三角形列表，坐标归一化，第三维为纵深比例，透明帧顶点数为0。每张纹理只读取一次alpha位掩码，各图集区域及其UV翻转分别缓存边界与轮廓。Render翻转在顶点变换中同步作用于几何，动画、缩放和太阳变化不重新扫描像素。

`TopDownShadowSystem`按轮廓缓存静态Mesh并拥有其生命周期，退出世界时统一释放；不释放AssetManager共享纹理。无法读取Pixmap的压缩/特殊纹理仅记录一次诊断并回退原切片投影，此类纹理仍可能有旧的横向退化，不能用整框实心阴影冒充轮廓。普通切图复用缓存；纹理内容原位重载时需重建阴影系统（其CPU缓存与GPU Mesh必须同时失效）。实际边缘精度仍受阴影缓冲分辨率影响。

### 26.2 阴影排序与会话查询（4.13.1）

观察图中的可绘制投影者按脚点稳定排序，同脚点保留订阅顺序；每帧脚点只取一次，复用排序槽位，将插入排序改为O(n log n)。仍保留本图屏外投影者，允许其阴影进入相机范围。点光继续沿用原投影路径。

菜单可通过`GameSnapshotManager.hasSnapshot()`判断当前是否已建立会话，不触发初始化或修改。隔离试验页临时更换快照时必须在世界释放后恢复原快照；原本没有会话时使用已有`setNull()`清空临时管理器，不保存试验实体。

## 27. 运行开销与配置边界（4.15.2）

- `EntitySerializer.readComponent`与实体/系统字段恢复共用严格标量转换：整数拒绝小数截断及越界，浮点拒绝NaN、无穷及溢出；布尔仅接受Boolean、大小写无关的`true/false`或数值0/1。非法值在读取边界报告，不再静默采用另一数值。整数及数字字符串保留long边界精度。
- `B2dSystem`在实际物理帧开始时调用一次`NavigationSystem.preparePhysicsFrame()`，按实时Body所属World建立移动者分组；每图每子步仅遍历本组。所有常驻地图仍正常步进，跨图后下个物理帧自动迁组，不暂停后台NPC。自定义物理循环须先调用`preparePhysicsFrame()`，再对各World的每个子步调用`preparePhysicsStep(physics, seconds)`；标准引擎入口自动完成。
- `RenderPhysicsSystem`仅在DEBUG实际绘制时创建调试渲染器，并在退出世界时幂等释放；非调试会话不创建其GL资源。
- `MapManager.animationIndex(tileset)`按图集对象身份缓存`TileAnimationIndex`，动作与帧形状描述只解析一次。`TileAnimations`通过`createAnimations(group)`取得独立播放实例；时间、随机状态、帧数组与时长数组相互隔离。`B2dBody`仍为每个实体独立创建Shape、Fixture及监听器，不再修改共享Tiled对象的FixDef动作/帧号。
- 图集源数据及`frameShapes(group)`中的MapObject按只读约定使用。工具原位修改动作/碰撞元数据后调用`MapManager.invalidateAnimationIndex(tileset)`；随后创建或reload的组件使用新描述，现有播放实例不会被自动重置。`AssetManager.dispose()`清空目录，缓存不持有游戏World或实体；普通切图不必失效。

发布补充（4.15.4）：JitPack先预热Wrapper，官方分发下载失败时依次回退华为云、腾讯镜像（仅改远程临时构建副本的URL），最多三个源；Wrapper始终以`distributionSha256Sum`校验Gradle官方公布的SHA256。正式build/publish只执行一次，编译和检查失败直接报告。4.15.2/4.15.3均在官方Gradle分发下载处遇HTTP 504，未执行代码编译；不移动旧标签，使用后续修订发布。本地默认仍用官方分发URL。

形状隔离补充（4.15.5）：`ShapeUtils.getShapeByMapObject`两个缩放入口先复制多边形顶点，再创建原生形状；重复实例化同一图块不再累乘修改源顶点。调用方仍负责释放返回的Shape，既有形状缩放规则不变。

## 28. 像素色板与索引对比（4.20.0）

`org.worldloom.utils.PixelPalette` 是无GL、无ECS的纯像素工具，用于绘画、图鉴、换色预览等：

```java
PixelPalette result = PixelPalette.extract(rgba8888, 48, 12, 128);
int[] palette = result.colors();   // 不透明RGBA8888色板，独立副本
int[] target = result.indices();   // 保留原像素顺序，透明位置为-1
int correct = PixelPalette.countMatches(target, paintedIndices);
```

- `extract` 按RGB整数步长量化，按像素权重进行确定性中位切分，再映射最近色；删除未使用颜色，不改变尺寸或裁掉轮廓。相同输入在不同电脑产生相同结果。
- 输入1～1048576个像素，步长1～255、色数上限1～256、透明阈值1～255；低于阈值的像素不参与颜色提取。全透明图返回空色板及全-1索引；调用方决定是否允许空图。
- `countMatches` 仅比较**同一色板**下的索引，忽略目标透明区域，-1可表示未填。返回命中数，分母、完成门槛、难度和价格由业务决定。相似原色应在提取阶段统一映射，不能对已经使用不同色板的索引直接判分。
- 不创建或释放Pixmap/Texture，不解析JSON，不维护缓存和画作数据；资源采样、快照DTO和生命周期由调用方负责。返回数组可自行保存，后续资源或算法升级不会修改已有快照。

### 运行开销补充（4.25.2）

- 跟随Y的ZIndex按实体运行地图的TMX整体高度计算，每帧每图读取一次；首层允许对象层，无尺寸元数据的手工地图回退首个瓦片层。固定index仍保持显式层级，不需要迁移组件或存档。
- 点光按实际照明圆与相机完整视锥保守相交筛选，包含阴影相机一纹素对齐余量；不能照入画面的灯不创建新的点光资源，也不执行逐灯更新/合成。能照入视域的屏外灯及投影者继续保留，灯光移动、开关、观察图和相机变化逐帧重算。

- 4.25.5：TileAnimSystem 对暂停动画不查询帧；播放时推进时间后仅采样一次，仍由业务显式设置暂停时的显示帧。
- 4.25.6：RenderUISystem 销毁世界时释放实现 Disposable 的注册UI资源，避免页面自有FBO和纹理跨世界残留。
- 4.25.7：MapManager按图集唯一图块修补纹理采样边缘，避免扩容地图初始化时按每个瓦片重复处理造成窗口短暂未响应。
- 4.25.10：俯视角点光采用场景颜色参与漫反射合成，减少暗色材质上的白雾感。
- 4.25.9：略过小型纯静态后台图的物理子步。
- 4.25.8：`combineTileShapes=false` 时按含碰撞对象的瓦片坐标解析物理层，保持原始形状语义并跳过空瓦片的对象遍历。

## Worldloom DevTools（4.29.0）

桌面开发工具单独构建，宿主的工具模块使用 JDK 21，业务模块无需引入桌面后端。JitPack 主坐标保持不变，工具作为独立的分类 JAR 取得。只使用命令行 TilePack 时仅需第一项。

~~~groovy
dependencies {
    implementation "com.github.IteratingSystem:worldloom:4.29.2:tilepack@jar"
    implementation "com.github.IteratingSystem:worldloom:4.29.2:devtools@jar"
    implementation "com.badlogicgames.gdx:gdx:1.14.2"
    implementation "com.badlogicgames.gdx:gdx-backend-lwjgl3:1.14.2"
    implementation "com.badlogicgames.gdx:gdx-platform:1.14.2:natives-desktop"
    implementation "com.badlogicgames.gdx:gdx-freetype:1.14.2"
    implementation "com.badlogicgames.gdx:gdx-freetype-platform:1.14.2:natives-desktop"
    implementation "com.kotcrab.vis:vis-ui:1.5.9"
    implementation "com.fasterxml.jackson.core:jackson-core:2.21.4"
}
~~~

在独立桌面启动类中按需注册，可通过 register(DevTool) 追加项目自己的工具页。

~~~java
Path root = Path.of("").toAbsolutePath();
WorldloomDevTools.builder().title("Project Tools")
    .tiled(new TiledPaths(root.resolve("assets/tiled"), root.resolve("art"), root))
    .i18n(List.of(root.resolve("assets/Bundle.properties"), root.resolve("assets/Bundle_en.properties")),
          Comparator.naturalOrder(), Pattern.compile("[a-zA-Z0-9_.]+"))
    .configs(root.resolve("assets"), List.of("data", "config"), root.resolve("guide.properties"))
    .windows(WindowsPackage.jar(root.resolve("build/app.jar"), "Demo", "1.0", root.resolve("dist"), null))
    .launch();
~~~

- 入口在 org.worldloom.devtools。TiledPaths 位于 tiled 子包，WindowsPackage 位于 packaging 子包。系统无中文字体时可用 font(Path) 设置备用字体。
- **Tiled** 支持 TilePack 的 pack.properties 布局。图块替换支持单 PNG 规则网格，含矩形格、间隔和边距。两次点击依次选择目标与来源，可以交换或复制。导入要求与格子同尺寸的 PNG。挂接 TilePack 的图集使用同名组目录，编辑前校验布局和源图一致性，原子提交零件及合成图，保留 TSX、TMX 和 GID。单图直接改 PNG，所有引用同一格的对象都会更新。改图前关闭外部编辑器，改后重新加载。命令行入口 org.worldloom.tilepack.TilePack 支持 init、pack、remove、rename、reserve，自定义目录使用构造器。
- **配置中心** 扫描指定目录下的 UTF-8 JSON、prop 和 properties，可新建、筛选字段、编辑原文、检查语法、检测外部修改并保存。项目说明表也是 UTF-8 properties。用 data/bank.json=银行、data/bank.json@=BankSystem、data/bank.json#cycleDays=周期天数 描述用途、读取位置和字段。数组下标统一写 []，通用字段用 *#id。字典末级可用通配符，例如 data/prices.json#ports[].items.*。单行普通属性选择定位值，跨行值和转义键从原文编辑。仅对 LibGDX 简写 JSON 追加 文件名!=libgdx。业务约束由项目校验。多语言页针对按点分组的 key=value 文件，排序与键格式由宿主指定。
- **Windows 便携包** 选择 Windows x64 JDK 21+，jar 模式要求已含依赖和 Main-Class 的可执行 JAR，最后一个参数是可选 ICO。内置运行时与 EXE 需一同分发。已有发布脚本可用 WindowsPackage.script(root, scriptPath)，脚本应支持 -JdkPath 并输出产物位置。自定义流水线可以直接实现 WindowsPackage。

### 4.30.0 可选组件、后台物理与阴影

- `EntityDatum.findCompMirror("组件名")` 可空且不打印缺失日志，适合可选属性。常用的大镜像按位置复用查询，索引不写入存档。
- 观察图持续步进，后台仅在无关节、无接触且确认全静态时跳步。引擎刚体创建、跨图和静态几何变更主动失效，直接调用原生接口改变刚体类型或等数量替换时调用 `world.getSystem(B2dSystem.class).bodyActivityChanged(physics)`。未通知时最多间隔 19 个物理帧复核。
- 太阳在光空间按精灵体积裁剪，点光按脚点高度范围筛选，相对顺序未变时复用排序。缩放事件忽略无可绘制区域的 0 或 1 像素尺寸，宿主还应暂停这些帧的渲染。

### 后台存档

在游戏线程调用 `var snapshot = engine.captureSave()`，再把 `snapshot.encode()` 和写盘放入同一个后台任务。交接后不要修改快照。活动世界、模板及系统字段与该快照分离，格式与同步 `engine.createSaveJson()` 相同，读取仍调用 `Worldloom.loadGame(json)`。

俯视投影自动按脚点分桶筛选相机、太阳光空间和可见点光源的候选，无需配置地图。旋转、切片及超出保守边界的精灵仍使用原有逐个筛选。
