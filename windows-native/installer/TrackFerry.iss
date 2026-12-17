#ifndef AppVersion
  #error AppVersion is required
#endif
#ifndef PublishDir
  #error PublishDir is required
#endif

[Setup]
AppId=TrackFerry.Native.Desktop
AppName=TrackFerry
AppVersion={#AppVersion}
AppPublisher=TrackFerry
DefaultDirName={localappdata}\Programs\TrackFerry
DefaultGroupName=TrackFerry
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.19041
DisableWelcomePage=no
DisableDirPage=no
UsePreviousAppDir=yes
DisableProgramGroupPage=yes
DisableReadyPage=yes
WizardStyle=modern dynamic windows11 hidebevels
SetupIconFile=..\src\TrackFerry.Desktop\Assets\brand\app.ico
WizardImageFile=art\wizard-light-100.png,art\wizard-light-150.png,art\wizard-light-200.png
WizardImageFileDynamicDark=art\wizard-dark-100.png,art\wizard-dark-150.png,art\wizard-dark-200.png
WizardImageStretch=yes
WizardSmallImageFile=art\small-100.png,art\small-125.png,art\small-150.png,art\small-200.png
WizardSmallImageFileDynamicDark=art\small-100.png,art\small-125.png,art\small-150.png,art\small-200.png
Compression=lzma2/max
SolidCompression=yes
OutputBaseFilename=trackferry-windows-{#AppVersion}-x64-setup
UninstallDisplayIcon={app}\TrackFerry.Desktop.exe
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "zhcn"; MessagesFile: "compiler:Languages\ChineseSimplified.isl"

[Messages]
zhcn.SetupWindowTitle=安装 TrackFerry {#AppVersion}
zhcn.WelcomeLabel1=欢迎上船
zhcn.WelcomeLabel2=TrackFerry {#AppVersion} · Windows 原生客户端%n%n把家里 NAS 的曲库，渡到这台电脑和小爱音箱上。%n%n这是 Beta 公测版：第一次和大家见面，还要多轮验证和迭代，不保证稳定使用。碰到问题欢迎反馈，我们一起把船修好。
zhcn.WizardSelectDir=放在哪儿
zhcn.SelectDirDesc=版本 {#AppVersion} · Beta · Windows x64
zhcn.SelectDirLabel3=默认装在你自己的用户目录，不需要管理员权限。
zhcn.SelectDirBrowseLabel=想换位置的话，输入路径或者点「浏览」。
zhcn.InstallingLabel=正在把 TrackFerry 搬上这台电脑，稍等片刻…
zhcn.FinishedHeadingLabel=上船啦
zhcn.FinishedLabelNoIcons=TrackFerry 已经装好。%n%n打开后填上服务端地址就能听歌；歌单、收藏和播放记录都在服务端，换台电脑也跟着走。
zhcn.FinishedLabel=TrackFerry 已经装好。%n%n打开后填上服务端地址就能听歌；歌单、收藏和播放记录都在服务端，换台电脑也跟着走。
zhcn.ClickFinish=点「完成」关闭安装程序。
zhcn.ButtonFinish=完成

[CustomMessages]
zhcn.DesktopShortcut=创建桌面快捷方式

[Files]
Source: "{#PublishDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs; Excludes: "startup.log"

[Icons]
Name: "{group}\TrackFerry"; Filename: "{app}\TrackFerry.Desktop.exe"
Name: "{group}\TrackFerry 使用模式"; Filename: "{app}\TrackFerry.Desktop.exe"; Parameters: "--action=experience"
; 选目录页上自己画的勾选框直接决定；任务页被跳过时 WizardSelectTasks 的选择会被默认值盖掉
Name: "{userdesktop}\TrackFerry"; Filename: "{app}\TrackFerry.Desktop.exe"; Check: WantDesktopIcon

[Run]
Filename: "{app}\TrackFerry.Desktop.exe"; Description: "启动 TrackFerry"; Flags: nowait postinstall skipifsilent
Filename: "{app}\TrackFerry.Desktop.exe"; Parameters: "/updated"; Flags: nowait skipifnotsilent; Check: IsAppUpdate

[Code]
var
  DesktopShortcut: TNewCheckBox;

procedure InitializeWizard;
begin
  WizardForm.SelectDirBitmapImage.Visible := False;
  WizardForm.SelectDirLabel.Left := WizardForm.DirEdit.Left;
  DesktopShortcut := TNewCheckBox.Create(WizardForm);
  DesktopShortcut.Parent := WizardForm.DirEdit.Parent;
  DesktopShortcut.Caption := CustomMessage('DesktopShortcut');
  // 桌面上已经有了（之前装时勾过）就默认勾上
  DesktopShortcut.Checked := FileExists(ExpandConstant('{userdesktop}\TrackFerry.lnk'));
  DesktopShortcut.SetBounds(
    WizardForm.DirEdit.Left,
    WizardForm.DirEdit.Top + WizardForm.DirEdit.Height + ScaleY(20),
    WizardForm.DirEdit.Width,
    ScaleY(24));
end;

procedure CurPageChanged(CurPageID: Integer);
begin
  if (CurPageID = wpSelectDir) and not WizardSilent then begin
    WizardForm.NextButton.Caption := SetupMessage(msgButtonInstall);
  end;
end;

function WantDesktopIcon(): Boolean;
begin
  // 静默更新不动桌面：已有的快捷方式留着，没有的也不新建
  Result := (not WizardSilent) and DesktopShortcut.Checked;
end;

function IsAppUpdate(): Boolean;
begin
  Result := ExpandConstant('{param:UPDATED|0}') = '1';
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if (CurUninstallStep = usPostUninstall) and (not UninstallSilent) then
    if MsgBox('同时删除本机缓存和登录信息？', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES then
      DelTree(ExpandConstant('{localappdata}\TrackFerry'), True, True, True);
end;
