@echo off
setlocal
cd /d "%~dp0.."
set "fw=%windir%\Microsoft.NET\Framework64\v4.0.30319"
if not exist ".work\temp" mkdir ".work\temp"
set "TEMP=%CD%\.work\temp"
set "TMP=%TEMP%"
"%fw%\csc.exe" /nologo /warnaserror /target:winexe /out:.work\Fixture.exe /r:System.Windows.Forms.dll tests\Fixture.cs
if errorlevel 1 exit /b 1
"%fw%\csc.exe" /nologo /warnaserror /target:exe /out:.work\Regression.exe /main:Regression /lib:"%fw%\WPF" /r:PresentationFramework.dll,PresentationCore.dll,WindowsBase.dll,System.Xaml.dll,System.IO.Compression.dll,System.IO.Compression.FileSystem.dll,System.Web.Extensions.dll,System.Windows.Forms.dll,System.Drawing.dll /resource:logo.png,logo.png MaaPcHelper.cs MaaEnd.cs SavedPaths.cs CheckUpdates.cs Storage.cs tests\SavedPathsTests.cs tests\StorageTests.cs
if errorlevel 1 exit /b 1
".work\Regression.exe"
exit /b %errorlevel%
