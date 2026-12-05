; PolarStar 性能监视器 - 原生 EXE 版安装脚本
; 打包 jpackage 生成的 PolarStar.exe + app + runtime
; 编译: ISCC.exe setup_exe.iss

#define MyAppName "PolarStar"
#define MyAppNameFull "PolarStar 性能监视器"
#define MyAppVersion "1.0.0"
#define MyAppPublisher "PolarStar"
#define MyAppExeName "PolarStar.exe"

[Setup]
AppId={{8F3C1A2E-5D47-4B69-9E21-7A4C0D8B6F13}
AppName={#MyAppNameFull}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppNameFull}
AllowNoIcons=yes
OutputDir=D:\性能监视器\安装包
OutputBaseFilename=PolarStar_Setup_{#MyAppVersion}
SetupIconFile=C:\Users\Administrator\AppData\Local\Programs\Inno Setup 7\SetupClassicIcon.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=6.1
DisableProgramGroupPage=yes

[Languages]
Name: "chinesesimplified"; MessagesFile: "compiler:Languages\ChineseSimplified.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "快捷方式:"; Flags: unchecked

[Files]
; 原生 exe 主程序（自带极星图标）
Source: "D:\性能监视器\绿色版\PolarStar\{#MyAppExeName}"; DestDir: "{app}"; Flags: ignoreversion
; 程序与配置
Source: "D:\性能监视器\绿色版\PolarStar\app\*"; DestDir: "{app}\app"; Flags: ignoreversion recursesubdirs createallsubdirs
; 自带运行时（jlink 精简 JRE）
Source: "D:\性能监视器\绿色版\PolarStar\runtime\*"; DestDir: "{app}\runtime"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#MyAppNameFull}"; Filename: "{app}\{#MyAppExeName}"; WorkingDir: "{app}"
Name: "{group}\卸载 {#MyAppNameFull}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppNameFull}"; Filename: "{app}\{#MyAppExeName}"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; WorkingDir: "{app}"; Description: "安装完成后启动 PolarStar"; Flags: nowait postinstall skipifsilent
