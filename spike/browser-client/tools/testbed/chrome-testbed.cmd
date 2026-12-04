@echo off
rem Copyright (C) 2026 Mike Dillmann (DivCurl)
rem GNU General Public License v3 or later; see LICENSE.
rem
rem The test bed's Chrome, for a driver that takes a browser's path but has no CS_TESTBED switch of
rem its own (spike/predownload/check.mjs --cmd): give it this file in place of chrome.exe.
rem It runs Testbed.java launch with CS_TESTBED's profile (default average) and CS_TESTBED_CHROME's
rem browser (default Chrome). CsCheck needs none of this: set CS_TESTBED.
setlocal
if "%CS_TESTBED%"=="" set "CS_TESTBED=average"
if "%CS_TESTBED_CHROME%"=="" set "CS_TESTBED_CHROME=C:\Program Files\Google\Chrome\Application\chrome.exe"
java "%~dp0..\Testbed.java" launch %CS_TESTBED% "%CS_TESTBED_CHROME%" %*
