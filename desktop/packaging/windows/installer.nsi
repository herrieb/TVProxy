; TVProxy for Windows: installs for the current user (no administrator needed)
; into %LOCALAPPDATA%\Programs\TVProxy, with Start menu and desktop shortcuts and
; an entry under Settings > Apps for uninstalling.
Unicode true
SetCompressor /SOLID lzma
!include "MUI2.nsh"

Name "Berrie TV"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\TVProxy"
InstallDirRegKey HKCU "Software\TVProxy" "InstallDir"
RequestExecutionLevel user
BrandingText "Berrie TV ${VERSION}"
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Berrie TV"
VIAddVersionKey "FileDescription" "Berrie TV installer"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "Berrie TV"

!define MUI_ICON "${IMAGE}\tvproxy.ico"
!define MUI_UNICON "${IMAGE}\tvproxy.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\TVProxy.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Start Berrie TV"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Dutch"

Section "Berrie TV"
  ; an update: close the running app (and its player) first
  ; only TVProxy's own processes (an mpv you use yourself is left alone)
  nsExec::Exec `powershell -NoProfile -NonInteractive -Command "Get-Process TVProxy,mpv -ErrorAction SilentlyContinue | Where-Object { $$_.Path -like '$INSTDIR\*' } | Stop-Process -Force"`
  Sleep 800
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\app"
  SetOutPath "$INSTDIR"
  File /r "${IMAGE}\*.*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  ; the shortcuts of the versions called "TVProxy" go; the new ones are called "Berrie TV"
  Delete "$SMPROGRAMS\TVProxy.lnk"
  Delete "$DESKTOP\TVProxy.lnk"
  CreateShortCut "$SMPROGRAMS\Berrie TV.lnk" "$INSTDIR\TVProxy.exe" "" "$INSTDIR\tvproxy.ico"
  CreateShortCut "$DESKTOP\Berrie TV.lnk" "$INSTDIR\TVProxy.exe" "" "$INSTDIR\tvproxy.ico"
  WriteRegStr HKCU "Software\TVProxy" "InstallDir" "$INSTDIR"
  !define UNINST "Software\Microsoft\Windows\CurrentVersion\Uninstall\TVProxy"
  WriteRegStr HKCU "${UNINST}" "DisplayName" "Berrie TV"
  WriteRegStr HKCU "${UNINST}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINST}" "Publisher" "Berrie TV"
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
  Delete "$SMPROGRAMS\Berrie TV.lnk"
  Delete "$DESKTOP\Berrie TV.lnk"
  Delete "$SMPROGRAMS\TVProxy.lnk"
  Delete "$DESKTOP\TVProxy.lnk"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\TVProxy"
  DeleteRegKey HKCU "Software\TVProxy"
  ; settings and the sign-in (%APPDATA%\TVProxy) are kept for a reinstall
SectionEnd
