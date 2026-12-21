' Inicia o JARVIS escondido (sem janela preta na tela).
Dim fso, pasta, shell
Set fso = CreateObject("Scripting.FileSystemObject")
pasta = fso.GetParentFolderName(WScript.ScriptFullName)
Set shell = CreateObject("WScript.Shell")
shell.Run Chr(34) & pasta & "\iniciar-jarvis.bat" & Chr(34), 0, False
