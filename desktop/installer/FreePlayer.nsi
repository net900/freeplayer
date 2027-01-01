Unicode True
!include "LogicLib.nsh"
!include "FileFunc.nsh"

!define APP_NAME "Free Player"
!define APP_VERSION "0.3.4"
!define APP_PUBLISHER "net900"
!define APP_EXE "free_player.exe"
!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\FreePlayer"
!define OLD_INNO_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\{8F3C2B1A-6D4E-4A7B-9C15-2E8D4F6A1B03}_is1"
!define SOURCE_EXE "..\target\release\fp-app.exe"
!define ICON "..\crates\fp-app\assets\icon.ico"

Name "${APP_NAME} ${APP_VERSION}"
OutFile "..\dist\FreePlayer-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\FreePlayer"
RequestExecutionLevel user
Icon "${ICON}"
UninstallIcon "${ICON}"
ShowInstDetails nevershow
ShowUninstDetails nevershow
BrandingText "Free Player"
SetCompressor /SOLID lzma

VIProductVersion "0.3.4.0"
VIAddVersionKey /LANG=1033 "ProductName" "${APP_NAME}"
VIAddVersionKey /LANG=1033 "FileDescription" "${APP_NAME} Setup"
VIAddVersionKey /LANG=1033 "CompanyName" "${APP_PUBLISHER}"
VIAddVersionKey /LANG=1033 "FileVersion" "0.3.4.0"
VIAddVersionKey /LANG=1033 "ProductVersion" "0.3.4"

Var FP_PID
Var FP_NOLAUNCH

Page directory
Page instfiles
UninstPage uninstConfirm
UninstPage instfiles

Function .onInit
  ${GetParameters} $R0

  ; Old Flutter clients launch the installer with Inno Setup switches:
  ; /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS /DIR=...
  ; New clients pass /S /FP_PID=<pid> /FP_RESTART=1.
  ${GetOptions} $R0 "/VERYSILENT" $R1
  ${IfNot} ${Errors}
    SetSilent silent
  ${EndIf}
  ${GetOptions} $R0 "/S" $R1
  ${IfNot} ${Errors}
    SetSilent silent
  ${EndIf}

  StrCpy $FP_PID ""
  ${GetOptions} $R0 "/FP_PID=" $R1
  ${IfNot} ${Errors}
    StrCpy $FP_PID $R1
  ${EndIf}

  StrCpy $FP_NOLAUNCH "0"
  ${GetOptions} $R0 "/FP_NOLAUNCH=1" $R1
  ${IfNot} ${Errors}
    StrCpy $FP_NOLAUNCH "1"
  ${EndIf}

  ; Keep the previous install folder (NSIS or legacy Inno Setup), unless the
  ; caller explicitly supplied /DIR=. Only accept a real absolute folder:
  ; an empty/root/relative value must never become the install target.
  ${GetOptions} $R0 "/DIR=" $R1
  ${If} ${Errors}
    ReadRegStr $R2 HKCU "${UNINST_KEY}" "InstallLocation"
    ${If} $R2 != ""
      StrCpy $INSTDIR $R2
    ${Else}
      ReadRegStr $R2 HKCU "${OLD_INNO_KEY}" "InstallLocation"
      ${If} $R2 != ""
        StrCpy $INSTDIR $R2
      ${EndIf}
    ${EndIf}
  ${Else}
    StrCpy $INSTDIR $R1
  ${EndIf}
  ; Reject empty, drive-root, or relative install paths (must look like X:\dir).
  StrCpy $R4 $INSTDIR 1 1
  StrLen $R5 $INSTDIR
  ${If} $INSTDIR == ""
  ${OrIf} $R4 != ":"
  ${OrIf} $R5 < 4
    StrCpy $INSTDIR "$LOCALAPPDATA\Programs\FreePlayer"
  ${EndIf}
FunctionEnd

Section "Install"
  ; Stop the old process and give it a moment to release files. Both the new
  ; app (/FP_PID) and legacy Flutter app (free_player.exe) use this name.
  ${If} $FP_PID != ""
    ExecWait '"$SYSDIR\taskkill.exe" /F /PID $FP_PID' $0
  ${EndIf}
  ExecWait '"$SYSDIR\taskkill.exe" /F /IM ${APP_EXE}' $0
  Sleep 800

  CreateDirectory "$INSTDIR"
  SetOutPath "$INSTDIR"
  ; Remove legacy Inno Setup / Flutter payload only when this really is the
  ; old Flutter install. Never recursively delete data/tools from an arbitrary
  ; user-selected folder.
  IfFileExists "$INSTDIR\flutter_windows.dll" 0 no_legacy_flutter
    RMDir /r "$INSTDIR\data"
    RMDir /r "$INSTDIR\tools"
  no_legacy_flutter:
  IfFileExists "$INSTDIR\unins000.exe" 0 no_legacy_inno
    RMDir /r "$INSTDIR\data"
    RMDir /r "$INSTDIR\tools"
  no_legacy_inno:
  Delete "$INSTDIR\unins000.exe"
  Delete "$INSTDIR\unins000.dat"
  Delete "$INSTDIR\flutter_windows.dll"
  Delete "$INSTDIR\update.exe"
  DeleteRegKey HKCU "${OLD_INNO_KEY}"

  ClearErrors
  File "/oname=${APP_EXE}" "${SOURCE_EXE}"
  IfErrors install_failed
  ClearErrors
  WriteUninstaller "$INSTDIR\uninstall.exe"
  IfErrors install_failed
  IfFileExists "$INSTDIR\${APP_EXE}" 0 install_failed
  IfFileExists "$INSTDIR\uninstall.exe" 0 install_failed
  Goto install_ok
  install_failed:
    CreateDirectory "$APPDATA\FreePlayer2"
    FileOpen $9 "$APPDATA\FreePlayer2\install.log" a
    FileSeek $9 0 END
    FileWrite $9 "[${APP_VERSION}] FAILED to write files into $INSTDIR (blocked by antivirus/permissions?)$\r$\n"
    FileClose $9
    IfSilent install_abort
    MessageBox MB_OK|MB_ICONSTOP "Free Player install failed: cannot write $INSTDIR. Check antivirus quarantine or folder permissions and retry."
  install_abort:
    Abort
  install_ok:
  CreateDirectory "$APPDATA\FreePlayer2"
  FileOpen $9 "$APPDATA\FreePlayer2\install.log" a
  FileSeek $9 0 END
  FileWrite $9 "[${APP_VERSION}] installed to $INSTDIR$\r$\n"
  FileClose $9

  WriteRegStr HKCU "${UNINST_KEY}" "DisplayName" "${APP_NAME}"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "${UNINST_KEY}" "Publisher" "${APP_PUBLISHER}"
  WriteRegStr HKCU "${UNINST_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayIcon" "$INSTDIR\${APP_EXE},0"
  WriteRegStr HKCU "${UNINST_KEY}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINST_KEY}" "QuietUninstallString" '"$INSTDIR\uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoRepair" 1

  RMDir /r "$SMPROGRAMS\Free Player"
  CreateDirectory "$SMPROGRAMS\Free Player"
  CreateShortcut "$SMPROGRAMS\Free Player\Free Player.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\${APP_EXE}" 0
  CreateShortcut "$SMPROGRAMS\Free Player\Uninstall Free Player.lnk" "$INSTDIR\uninstall.exe"
  CreateShortcut "$DESKTOP\Free Player.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\${APP_EXE}" 0

  ; Reopen the freshly installed app for silent updates (both old and new
  ; clients exit before/while the installer runs). /FP_NOLAUNCH=1 is only for
  ; automated installer checks.
  ${If} $FP_NOLAUNCH != "1"
    ExecShell "open" "$INSTDIR\${APP_EXE}" "" SW_SHOWNORMAL
  ${EndIf}
SectionEnd

Section "Uninstall"
  ExecWait '"$SYSDIR\taskkill.exe" /F /IM ${APP_EXE}' $0
  Sleep 300
  Delete "$INSTDIR\${APP_EXE}"
  Delete "$INSTDIR\uninstall.exe"
  Delete "$DESKTOP\Free Player.lnk"
  RMDir /r "$SMPROGRAMS\Free Player"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${UNINST_KEY}"
  DeleteRegKey HKCU "${OLD_INNO_KEY}"
  DeleteRegKey HKCU "Software\Classes\FreePlayer2.Video"
  DeleteRegKey HKCU "Software\Classes\Applications\${APP_EXE}"
  DeleteRegKey HKCU "Software\Classes\Applications\fp-app.exe"
  DeleteRegKey HKCU "Software\Classes\freeplayer"
  DeleteRegValue HKCU "Software\RegisteredApplications" "FreePlayer2"
  DeleteRegValue HKCU "Software\Classes\.mp4\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.mkv\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.avi\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.mov\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.webm\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.flv\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.ts\OpenWithProgids" "FreePlayer2.Video"
  DeleteRegValue HKCU "Software\Classes\.m4v\OpenWithProgids" "FreePlayer2.Video"
SectionEnd
