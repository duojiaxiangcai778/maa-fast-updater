@echo off
setlocal
cd /d "%~dp0"
set "fw=%windir%\Microsoft.NET\Framework64\v4.0.30319"
if not exist ".work\temp" mkdir ".work\temp"
set "TEMP=%CD%\.work\temp"
set "TMP=%TEMP%"
"%fw%\csc.exe" /nologo /optimize+ /target:winexe /out:.work\MaaPcHelper.exe /lib:"%fw%\WPF" /r:PresentationFramework.dll,PresentationCore.dll,WindowsBase.dll,System.Xaml.dll,System.IO.Compression.dll,System.IO.Compression.FileSystem.dll,System.Web.Extensions.dll,System.Windows.Forms.dll,System.Drawing.dll /resource:logo.png,logo.png /win32icon:Maa.ico MaaPcHelper.cs MaaEnd.cs SavedPaths.cs CheckUpdates.cs Storage.cs
exit /b %errorlevel%
