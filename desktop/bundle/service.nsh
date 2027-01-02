; The service runs from the folder of the app: it stops before its files are replaced.
!macro NSIS_HOOK_PREINSTALL
  ${If} ${FileExists} "$INSTDIR\waevue-service.exe"
    nsExec::Exec '"$INSTDIR\waevue-service.exe" uninstall'
    Pop $0
  ${EndIf}
!macroend

!macro NSIS_HOOK_POSTINSTALL
  nsExec::ExecToLog '"$INSTDIR\waevue-service.exe" install'
  Pop $0
  ${If} $0 != 0
    DetailPrint "waevue-service: $0"
  ${EndIf}
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  nsExec::Exec '"$INSTDIR\waevue-service.exe" uninstall'
  Pop $0
!macroend
