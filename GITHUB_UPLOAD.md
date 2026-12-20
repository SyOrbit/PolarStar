# 上传到 GitHub

## 1. 创建仓库

在 GitHub 上新建一个 **空仓库**（不要勾选 README / .gitignore / License），
仓库名建议 `PolarStar`。

## 2. 替换占位符

解压本压缩包后，全局替换 README.md 里的 `OWNER` 为你的 GitHub 用户名：

```
https://github.com/OWNER/PolarStar   ->   https://github.com/你的用户名/PolarStar
```

出现的位置：README.md 的徽章、快速开始、贡献章节。

## 3. 初始化并推送

```bash
cd PolarStar

git init
git add .
git commit -m "Initial release: PolarStar v1.0.0"
git branch -M main
git remote add origin https://github.com/OWNER/PolarStar.git
git push -u origin main
```

## 4. 补齐截图

把界面截图放到 `docs/screenshots/`，然后修改 README.md 中这段：

```markdown
| 深色主题 | 浅色主题 |
|:--:|:--:|
| *（此处放置截图 `docs/screenshots/dark.png`）* | *（此处放置截图 `docs/screenshots/light.png`）* |
```

替换为：

```markdown
| 深色主题 | 浅色主题 |
|:--:|:--:|
| ![深色主题](docs/screenshots/dark.png) | ![浅色主题](docs/screenshots/light.png) |
```

## 5. 发布版本（可选）

在 GitHub 仓库的 **Releases** 页新建 tag，把打包好的
`PolarStar_Setup_1.0.0.exe` 作为附件上传即可。

---

## 打包安装包

```bash
package.bat
```

需要 JDK 21+ 与 [Inno Setup 7](https://jrsoftware.org/isdl.php)。
产物在 `dist/` 目录。

---

## 注意事项

- `.gitignore` 已排除所有构建产物与本地工具目录，正常 `git add .` 不会误提交
- `jna.jar` **不随仓库分发**，请通过 Maven 拉取；`build.bat` 需要它时请手动放入 `lib/`
- 仓库默认不含你的构建产物（`out/`、`PolarStar.jar`、`dist/` 等）
- `LICENSE` 当前为 MIT，如需更换协议直接替换该文件并同步 README 末尾说明
