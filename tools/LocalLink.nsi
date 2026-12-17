Target amd64-unicode
Unicode true
Name "Local Link"
OutFile "../dist/LocalLink.exe"
Icon "LocalLink.ico"
RequestExecutionLevel user
SilentInstall silent
SetCompressor zlib
!include "FileFunc.nsh"
!include "LogicLib.nsh"

Section
  StrCpy $INSTDIR "$LOCALAPPDATA\Programs\LocalLink\${BUILD_ID}"
  SetOutPath "$INSTDIR"
  IfFileExists "$INSTDIR\ready" launch
  File "${APP_JAR}"
  File "..\dist\LocalLink-QR.jar"
  File "..\LICENSE"
  SetOutPath "$INSTDIR\runtime"
  File /r "${JRE}\*"
  IfErrors failed
  FileOpen $0 "$INSTDIR\ready" w
  FileClose $0
launch:
  SetOutPath "$INSTDIR"
  ${GetParameters} $0
  ${If} $0 == "/QR"
    Exec '"$INSTDIR\runtime\bin\javaw.exe" -jar "$INSTDIR\LocalLink-QR.jar"'
  ${Else}
    Exec '"$INSTDIR\runtime\bin\javaw.exe" -jar "$INSTDIR\locallink.jar" gui'
  ${EndIf}
  IfErrors failed
  Quit
failed:
  MessageBox MB_ICONSTOP "Не удалось запустить Local Link. Проверьте свободное место и права записи в $INSTDIR."
  SetErrorLevel 1
SectionEnd
