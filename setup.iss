; ============================================================
;  PolarStar - Windows 原生安装包脚本 (Inno Setup 7)
;
;  安装包统一内置 32 位 JRE 8 + PerfMonitor.jar，通过 javaw 启动：
;    - 32 位 Windows 7 SP1 / 8 / 10 可直接运行
;    - 64 位 Windows 7 SP1 / 8 / 10 / 11 通过 WoW64 运行 32 位 JRE
;
;  构建步骤：
;    1) 编译 jar            build.bat
;    2) 准备 32 位精简 JRE  -> jre8-x86\
;    3) ISCC.exe setup_exe.iss
;
;  路径全部相对于本脚本所在目录，无需修改。
; ============================================================

;  版本号来自 version_def.iss（由 package.bat 依据 VERSION.txt 自动生成）
;  每次打包成功后脚本会自动把 VERSION.txt 的版本 +0.1
#include "version_def.iss"

#define MyAppName "PolarStar"
#define MyAppNameFull "PolarStar 任务管理器"
#define MyAppPublisher "PolarStar"
#define MyAppExeName "PolarStar.exe"

[Setup]
AppId={{8F3C1A2E-5D47-4B69-9E21-7A4C0D8B6F13}
AppName={#MyAppNameFull}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppCopyright=Copyright (C) 2026 PolarStar
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppNameFull}
AllowNoIcons=yes
OutputDir=.\安装包
OutputBaseFilename=PolarStar_Setup_{#MyAppVersion}
SetupIconFile=.\icon.ico
UninstallDisplayIcon={app}\icon.ico
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesInstallIn64BitMode=x64compatible
; Windows 7 SP1 及以上（同时支持 32 位与 64 位；Java 8 与 Inno Setup 7 的最低要求）
MinVersion=6.1sp1
DisableProgramGroupPage=yes

[Languages]
Name: "chinesesimplified"; MessagesFile: "compiler:Languages\ChineseSimplified.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "快捷方式:"; Flags: unchecked

[Files]
; 通用图标（快捷方式 / 卸载显示）
Source: ".\icon.ico"; DestDir: "{app}"; Flags: ignoreversion
; 统一使用 32 位精简 JRE 8，32/64 位 Windows 均可运行
Source: ".\jre8-x86\*"; DestDir: "{app}\jre8"; Flags: ignoreversion recursesubdirs createallsubdirs
; 主程序 jar（fat jar，已内置 JNA）
Source: ".\PerfMonitor.jar"; DestDir: "{app}\app"; Flags: ignoreversion

[Icons]
Name: "{group}\{#MyAppNameFull}"; Filename: "{app}\jre8\bin\javaw.exe"; Parameters: "-jar ""{app}\app\PerfMonitor.jar"""; WorkingDir: "{app}"; IconFilename: "{app}\icon.ico"
Name: "{group}\卸载 {#MyAppNameFull}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppNameFull}"; Filename: "{app}\jre8\bin\javaw.exe"; Parameters: "-jar ""{app}\app\PerfMonitor.jar"""; WorkingDir: "{app}"; IconFilename: "{app}\icon.ico"; Tasks: desktopicon

[Run]
Filename: "{app}\jre8\bin\javaw.exe"; Parameters: "-jar ""{app}\app\PerfMonitor.jar"""; WorkingDir: "{app}"; Description: "安装完成后启动 PolarStar 任务管理器"; Flags: nowait postinstall skipifsilent
