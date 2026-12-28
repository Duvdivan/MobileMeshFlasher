# Keep every name as it is in the source: the app is open source, and a readable crash report is worth more
# than the few kilobytes shorter names would save.
-dontobfuscate

# The USB serial library finds its drivers by reflection (UsbSerialProber, ProbeTable).
-keep class com.hoho.android.usbserial.driver.** { *; }
