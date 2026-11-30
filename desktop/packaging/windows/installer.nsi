; TVProxy for Windows: installs for the current user (no administrator needed)
; into %LOCALAPPDATA%\Programs\TVProxy, with Start menu and desktop shortcuts and
; an entry under Settings > Apps for uninstalling.
Unicode true
SetCompressor /SOLID lzma
!include "MUI2.nsh"

Name "TVProxy"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\TVProxy"
InstallDirRegKey HKCU "Software\TVProxy" "InstallDir"
RequestExecutionLevel user
BrandingText "TVProxy ${VERSION}"
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "TVProxy"
VIAddVersionKey "FileDescription" "TVProxy installer"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "TVProxy"

!define MUI_ICON "${IMAGE}\tvproxy.ico"
!define MUI_UNICON "${IMAGE}\tvproxy.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\TVProxy.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Start TVProxy"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Dutch"

Section "TVProxy"
  ; an update: close the running app (and its player) first
  ; only TVProxy's own processes (an mpv you use yourself is left alone)
  nsExec::Exec `powershell -NoProfile -NonInteractive -Command "Get-Process TVProxy,mpv -ErrorAction SilentlyContinue | Where-Object { $$_.Path -like '$INSTDIR\*' } | Stop-Process -Force"`
  Sleep 800
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\app"
  SetOutPath "$INSTDIR"
  File /r "${IMAGE}\*.*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortCut "$SMPROGRAMS\TVProxy.lnk" "$INSTDIR\TVProxy.exe" "" "$INSTDIR\tvproxy.ico"
  CreateShortCut "$DESKTOP\TVProxy.lnk" "$INSTDIR\TVProxy.exe" "" "$INSTDIR\tvproxy.ico"
  WriteRegStr HKCU "Software\TVProxy" "InstallDir" "$INSTDIR"
  !define UNINST "Software\Microsoft\Windows\CurrentVersion\Uninstall\TVProxy"
  WriteRegStr HKCU "${UNINST}" "DisplayName" "TVProxy"
  WriteRegStr HKCU "${UNINST}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINST}" "Publisher" "TVProxy"
  WriteRegStr HKCU "${UNINST}" "DisplayIcon" "$INSTDIR\tvproxy.ico"
  WriteRegStr HKCU "${UNINST}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINST}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${UNINST}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINST}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  ; only TVProxy's own processes (an mpv you use yourself is left alone)
  nsExec::Exec `powershell -NoProfile -NonInteractive -Command "Get-Process TVProxy,mpv -ErrorAction SilentlyContinue | Where-Object { $$_.Path -like '$INSTDIR\*' } | Stop-Process -Force"`
  Sleep 800
  Delete "$SMPROGRAMS\TVProxy.lnk"
  Delete "$DESKTOP\TVProxy.lnk"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\TVProxy"
  DeleteRegKey HKCU "Software\TVProxy"
  ; settings and the sign-in (%APPDATA%\TVProxy) are kept for a reinstall
SectionEnd
