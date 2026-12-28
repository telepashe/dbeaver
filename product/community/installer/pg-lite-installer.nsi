; ============================================================================
; DBeaver PG Lite - Windows installer (NSIS 3.x, Unicode)
;
; Usage (from repo root, after the Windows product has been materialized and
; the JRE has been bundled into the product directory):
;
;   makensis -DPRODUCT_DIR="<...>/win32/win32/x86_64/dbeaver" ^
;            -DOUT_FILE="dbeaver-ce-pg-lite-<version_tag>-win32-x86_64-setup.exe" ^
;            -DAPP_VERSION="26.3.2-20261228-r12-fbba020" ^
;            -DVI_VERSION="26.3.2.12" ^
;            product/community/installer/pg-lite-installer.nsi
;
; Parameters (all optional, defaults below):
;   PRODUCT_DIR   Materialized Windows product directory (contains dbeaver.exe,
;                 dbeaver.ini, jre/, plugins/, features/, configuration/, ...).
;                 Its whole contents are copied into $INSTDIR.
;   OUT_FILE      Output installer .exe path.
;   APP_VERSION   Version shown in Add/Remove Programs (DisplayVersion), window
;                 title, finish page and file version string (e.g. 26.3.2-20261228-r12-fbba020).
;   VI_VERSION    Numeric 4-part version for the PE fixed version info
;                 (e.g. 26.3.2.12). Must be four dot-separated numbers.
;
; Per-user install: no administrator rights needed.
;   Default directory : %LOCALAPPDATA%\DBeaver (changeable on the directory page)
;   Registry          : HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\DBeaver
;   Start menu        : %APPDATA%\Microsoft\Windows\Start Menu\Programs\DBeaver PG Lite
; ============================================================================

Unicode True
ManifestDPIAware true

!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "FileFunc.nsh"

; ----- Parameters & defaults ------------------------------------------------
!ifndef PRODUCT_DIR
  !define PRODUCT_DIR "${__FILEDIR__}/../../target/products/org.jkiss.dbeaver.core.product/win32/win32/x86_64/dbeaver"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "${__FILEDIR__}/../../../dbeaver-ce-pg-lite-win32-x86_64-setup.exe"
!endif
!ifndef APP_VERSION
  !define APP_VERSION "26.3.2-dev"
!endif
!ifndef VI_VERSION
  !define VI_VERSION "26.3.2.0"
!endif

!define PRODUCT_NAME "DBeaver PG Lite"
!define PRODUCT_PUBLISHER "DBeaver Community custom build (telepashe/dbeaver)"
!define PRODUCT_COPYRIGHT "Apache License 2.0 - DBeaver Corp and others"
!define PRODUCT_EXE "dbeaver.exe"
!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\DBeaver"
!define STARTMENU_DIR "$SMPROGRAMS\DBeaver PG Lite"
!define APP_ICON "${__FILEDIR__}/../icons/dbeaver.ico"

; ----- PE version resource (File properties -> Details) ---------------------
VIProductVersion "${VI_VERSION}"
VIAddVersionKey "ProductName" "${PRODUCT_NAME}"
VIAddVersionKey "FileDescription" "DBeaver PG Lite Installer"
VIAddVersionKey "ProductVersion" "${APP_VERSION}"
VIAddVersionKey "FileVersion" "${APP_VERSION}"
VIAddVersionKey "CompanyName" "${PRODUCT_PUBLISHER}"
VIAddVersionKey "LegalCopyright" "${PRODUCT_COPYRIGHT}"
VIAddVersionKey "Comments" "PostgreSQL-only lightweight DBeaver CE build"

; ----- General settings -----------------------------------------------------
Name "${PRODUCT_NAME} ${APP_VERSION}"
BrandingText "${PRODUCT_NAME} ${APP_VERSION}"
OutFile "${OUT_FILE}"
InstallDir "$LOCALAPPDATA\DBeaver"
InstallDirRegKey HKCU "${UNINSTALL_KEY}" "InstallLocation"
RequestExecutionLevel user
ShowInstDetails show
ShowUninstDetails show
SetCompressor /SOLID lzma
SetCompressorDictSize 32

; ----- MUI pages ------------------------------------------------------------
!define MUI_ABORTWARNING
!define MUI_ICON "${APP_ICON}"
!define MUI_UNICON "${APP_ICON}"

!define MUI_WELCOMEPAGE_TITLE "${PRODUCT_NAME} ${APP_VERSION} 설치"
!define MUI_WELCOMEPAGE_TEXT "PostgreSQL 전용으로 경량화한 DBeaver CE (PG Lite) ${APP_VERSION} 버전을 설치합니다.$\r$\n$\r$\n- 설치 위치: 기본 $LOCALAPPDATA\DBeaver (사용자 전용, 관리자 권한 불필요)$\r$\n- 포함: Java 25 JRE, 플러그인 전체$\r$\n- 제거: Windows 설정 > 앱 (또는 시작 메뉴의 Uninstall)$\r$\n$\r$\n계속하려면 [다음]을 누르세요."

!define MUI_DIRECTORYPAGE_TEXT_TOP "설치할 폴더를 선택하세요. 기본 경로는 현재 사용자 전용 폴더($LOCALAPPDATA\DBeaver)이며 관리자 권한 없이 설치됩니다. 다른 폴더를 선택하는 경우 쓰기 권한이 있는 빈 폴더여야 합니다."

!define MUI_FINISHPAGE_RUN "$INSTDIR\${PRODUCT_EXE}"
!define MUI_FINISHPAGE_RUN_TEXT "${PRODUCT_NAME} 지금 실행"
!define MUI_FINISHPAGE_TITLE "${PRODUCT_NAME} ${APP_VERSION} 설치 완료"
!define MUI_FINISHPAGE_TEXT "${PRODUCT_NAME} ${APP_VERSION} 설치가 완료되었습니다.$\r$\n$\r$\n설치 위치: $INSTDIR"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_UNPAGE_FINISH

!insertmacro MUI_LANGUAGE "Korean"
!insertmacro MUI_LANGUAGE "English"

; ----- Installer sections ----------------------------------------------------
Section "DBeaver PG Lite" SecMain
  SectionIn RO
  SetShellVarContext current
  SetOverwrite on

  ; 1) 대상 폴더 검사: 비어 있거나, 기존 DBeaver 설치 폴더여야 한다.
  StrCpy $R0 ""
  FindFirst $R1 $R2 "$INSTDIR\*.*"
  ${Do}
    ${If} $R2 == ""
      ${Break}
    ${EndIf}
    ${If} $R2 != "."
    ${AndIf} $R2 != ".."
      StrCpy $R0 $R2
      ${Break}
    ${EndIf}
    FindNext $R1 $R2
  ${Loop}
  FindClose $R1
  ${If} $R0 != ""
  ${AndIfNot} ${FileExists} "$INSTDIR\${PRODUCT_EXE}"
    MessageBox MB_OK|MB_ICONSTOP "선택한 폴더에 DBeaver가 아닌 다른 파일이 들어 있습니다.$\r$\n$\r$\n$INSTDIR$\r$\n$\r$\nDBeaver는 전용 빈 폴더(기본: $LOCALAPPDATA\DBeaver)에만 설치합니다.$\r$\n[뒤로]를 눌러 다른 폴더를 선택하세요." /SD IDOK
    Abort "설치 폴더가 비어 있지 않습니다: $INSTDIR"
  ${EndIf}

  ; 2) 기존 DBeaver 설치(이전 버전 또는 공식 DBeaver)가 있으면 조용히 제거 후 교체
  ${If} ${FileExists} "$INSTDIR\uninstall.exe"
    MessageBox MB_OKCANCEL|MB_ICONQUESTION "이 폴더에 이전에 설치한 DBeaver가 있습니다.$\r$\n$\r$\n기존 설치를 제거한 뒤 ${APP_VERSION} 버전으로 교체합니다.$\r$\n계속할까요?" /SD IDOK IDOK upgrade_ok
    Abort "이전 설치 교체를 취소했습니다."
  upgrade_ok:
    DetailPrint "이전 설치를 제거하는 중..."
    ExecWait '"$INSTDIR\uninstall.exe" /S _?=$INSTDIR' $0
    ; _?= 로 실행하면 제거 프로그램이 자신을 지우지 못하므로 직접 삭제
    Delete "$INSTDIR\uninstall.exe"
    Sleep 300
  ${EndIf}

  ; 3) 제품 파일 복사 (dbeaver.exe, dbeaver.ini, jre/, plugins/, features/, configuration/ 등 전체)
  SetOutPath "$INSTDIR"
  DetailPrint "${PRODUCT_NAME} ${APP_VERSION} 파일을 복사하는 중..."
  File /r "${PRODUCT_DIR}/*"

  ; 4) 제거 프로그램 작성
  WriteUninstaller "$INSTDIR\uninstall.exe"

  ; 5) 시작 메뉴 바로가기
  CreateDirectory "${STARTMENU_DIR}"
  CreateShortCut "${STARTMENU_DIR}\DBeaver.lnk" "$INSTDIR\${PRODUCT_EXE}" "" "$INSTDIR\${PRODUCT_EXE}" 0
  CreateShortCut "${STARTMENU_DIR}\Uninstall.lnk" "$INSTDIR\uninstall.exe" "" "$INSTDIR\uninstall.exe" 0

  ; 6) Windows 설정 > 앱 (프로그램 추가/제거) 등록 - HKCU
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "${PRODUCT_NAME}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "${PRODUCT_PUBLISHER}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\${PRODUCT_EXE},0"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINSTALL_KEY}" "QuietUninstallString" '"$INSTDIR\uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $R3 $R4 $R5
  IntFmt $R3 "%d" $R3
  IntFmt $R6 "0x%08X" $R3
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "EstimatedSize" "$R6"

  DetailPrint "${PRODUCT_NAME} ${APP_VERSION} 설치 완료 (크기: $R3 KB, 위치: $INSTDIR)"
SectionEnd

; ----- Uninstaller ----------------------------------------------------------
Function un.onInit
  SetShellVarContext current
FunctionEnd

Section "Uninstall"
  SetShellVarContext current

  ; 시작 메뉴 바로가기
  Delete "${STARTMENU_DIR}\DBeaver.lnk"
  Delete "${STARTMENU_DIR}\Uninstall.lnk"
  RMDir "${STARTMENU_DIR}"

  ; 프로그램 추가/제거 레지스트리
  DeleteRegKey HKCU "${UNINSTALL_KEY}"

  ; 설치 폴더 전체 삭제 ($INSTDIR 하위 파일/폴더)
  RMDir /r "$INSTDIR"
SectionEnd
