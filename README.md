# 寻绘 · XunHui

从手机相册里找回插画出处。选中保存过的图片，寻绘会按作品列出画师、发布链接和可下载的版本，方便你比较分辨率与文件大小，再决定保存哪一张。

**Android 11 及以上**　·　Kotlin / Jetpack Compose　·　简体中文

[下载 v0.7.0 体验版 APK](https://github.com/generves/XunHui/releases/download/v0.7.0/XunHui-0.7.0.apk)　·　[版本说明与校验值](https://github.com/generves/XunHui/releases/tag/v0.7.0)　·　[使用指南](docs/guide.md)

<p align="center">
  <img src="docs/screenshots/gallery.png" width="31%" alt="自由选择，按日期划定图片范围">
  <img src="docs/screenshots/results.png" width="31%" alt="高清结果，对比本地与不同来源的分辨率和大小">
  <img src="docs/screenshots/comparison.png" width="31%" alt="新旧对比，检查保存结果和旧图保留原因">
</p>

<p align="center"><sub>从左到右依次为自由选择、高清结果和新旧对比。截图使用模拟器、示例图片和模拟搜索结果。</sub></p>

## 第一次使用

1. **选图**　首次授权会记下当前图库进度。下次打开会预选新增图片，也可以点「上次未处理」找回遗漏的图片，或从其他应用分享图片到寻绘。
2. **查找出处**　点「开始搜索」。默认通过 IQDB 查找 Danbooru 收录的图片，再读取关联的 Pixiv 作品。展开结果可查看其他来源、作品分页和相似图。
3. **对比和保存**　长按图片可以放大查看。默认优先选择分辨率更高的对应图。宽高完全相同时，如果能确定双方文件大小，优先选择比本地文件更大的版本。文件大不一定更清晰。
4. **整理相册**　在「相册管理」中新建相册或从设备导入，按画师分类。寻绘相册保存本地图片的引用，可把一张图加入多个相册，无需复制文件。

「下载并替换」会先保存新图。只有分辨率提高、画面复核通过且原图可由系统管理时，才会请求系统将旧图移入回收站。同尺寸图片和 GIF 原件会保留。请在系统确认页核对图片。

## 搜图与隐私

- 浏览相册时不会在后台自动搜图。主动搜索或按画师分类时，需要在线识别的图片会以最长边不超过 768 像素的 JPEG 缩略图发送给所用的搜图服务。请避免提交私人照片。
- 基础搜索无需账号。设置中可以登录 Pixiv，或配置自己的 SauceNAO、Danbooru 凭据。可见作品和下载权限由各站点决定。Google 识图需要手动分享和补充链接。
- 检索受站点收录、接口变化和请求限额影响。分类和匹配可能出错，可在图片详情里更正画师。请尊重作者的使用限制。

## 从源码构建

使用 Android Studio 打开仓库，安装 Android SDK Platform 37.2 和 Build Tools 36.0.0。项目附带 Gradle 9.9.4 Wrapper。已使用 Android Studio 内置 JDK 25 构建。

在 Windows PowerShell 中运行

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assemblePreview
```

在 macOS 或 Linux 中运行

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assemblePreview
```

安装包生成在 `app/build/outputs/apk/preview/app-preview.apk`。体验版关闭调试，使用构建机器的 Android 测试签名。自行构建的 APK 与发布版签名可能不同，无法直接覆盖安装。卸载会清除寻绘里的相册、设置和本地记录。

## 验证范围

v0.7.0 已在 Android 17 模拟器上测试选区定位、图片标记和新旧图对比。限流重试及同尺寸文件的默认选择使用模拟响应验证。真实 Pixiv 账号登录、受限原图下载与小米澎湃 OS 真机兼容性仍待验证。
