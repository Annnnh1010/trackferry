# android-native 复刻约定

> 完整设计一致性体系见仓库根目录的 `design/parity/README.md`。

## 硬约束

- **不得手写颜色、尺寸、字号**：一律引用 `DesignTokens.kt`；缺的先加进 `design/tokens.json` 再运行 `python3 design/generate.py`。`DesignTokens.kt` **不得手改**。
- **逐源码复刻底层组件**：页面背后引用的每一个 `web/src/components/*.tsx` 都必须逐文件读完再复刻，严禁脑补字段、自造文案或删减交互。
- **元素打标记**：做一个界面就给对应元素打 `Modifier.spec(id, radius, font, padLeft, padRight)`，并让 `SpecParityTest` 覆盖这一页。
- **一次只交一个组件或一页**，不铺大摊子。

## 声称完成前必须跑

```sh
python3 design/parity/check_generated.py
node design/parity/literals.mjs
cd android-native && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ANDROID_HOME=/Users/madrays/Library/Android/sdk ./gradlew testDebugUnitTest --console=plain
```

并附上 `SpecParityTest` 与 `literals.mjs` 的真实结果；差异超过阈值不得说“已完成”或“基本一致”。
