' Only for shortcuts made before December 2026: new ones start ToTV.ps1 directly (see Install-ToTV.ps1).
' Starts To TV without a console window flashing. Files dropped on the shortcut arrive as arguments.
Set sh = CreateObject("WScript.Shell")
dir = CreateObject("Scripting.FileSystemObject").GetParentFolderName(WScript.ScriptFullName)
cmd = "powershell.exe -NoProfile -ExecutionPolicy Bypass -STA -WindowStyle Hidden -File """ & dir & "\ToTV.ps1"""
For Each a In WScript.Arguments
    cmd = cmd & " """ & a & """"
Next
sh.Run cmd, 0, False
