# MaiHoku Java/JNI 观察样例

`src/java/payload/MaiHokuProbe.java` 使用同一 `onStart` 和 `.dexs` 入口，支持立即部署或保存为启动配置。入口先验证 `profile-1.3.4.json` 所列 APK 摘要；类名、方法名、业务 JSON 键均留在样例。其他目标版本需要单独的 profile，不能只改版本号后假定映射兼容。

它观察应用自己的 Java/JNI、Service/Binder、报表和 UI 边界，通过窗口内的 JSON 事件关联同一对象。窗口仅属于当前线程；线程切换不自动继承因果关系。`getPids/getPidsForCommands/readProcFile/readProcLines` 使用只读观察例外，普通 `hook()` 仍拒绝。观察中不修改参数、返回值或异常，也不读取 Binder Parcel 或网络流。

事件默认保留有界字符串/基本类型/数组摘要，可能包含所选方法接收的数据；界面按用户读取的页导出 JSONL。停止或更新后旧代停止产出。耗时含观察开销，不能当成无插桩性能数据。

该样例不实现 libc、ELF constructor 前、isolated/App Zygote 或 root syscall 能力。配置中的 APK 版本和摘要必须与目标一致。Android 17 的 JNI 观察需要 `third_party/patches` 所述 LSP 原方法帧修复，缺失时预览和注册均拒绝。
