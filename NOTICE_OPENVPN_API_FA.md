# اطلاعیه مجوز و انتساب API خارجی OpenVPN

تعریف‌های AIDL و کلاس `APIVpnProfile` در این پروژه بر پایه نمونه رسمی کنترل از برنامه خارجی پروژه OpenVPN for Android هستند:

- مخزن: https://github.com/schwabe/ics-openvpn
- نمونه remoteExample: https://github.com/schwabe/ics-openvpn/tree/master/remoteExample
- رابط سرویس: https://github.com/schwabe/ics-openvpn/blob/master/remoteExample/src/main/aidl/de/blinkt/openvpn/api/IOpenVPNAPIService.aidl
- کلاس APIVpnProfile: https://github.com/schwabe/ics-openvpn/blob/master/remoteExample/src/main/java/de/blinkt/openvpn/api/APIVpnProfile.java

طبق مستندات مخزن بالادستی، نمونه remoteExample تحت Apache License 2.0 است و AIDL خارجی برای کنترل برنامه نصب‌شده از مجوز GPLv2 موتور OpenVPN مستثناست. متن Apache License 2.0 در فایل `LICENSE-OpenVPN-Remote-API.txt` قرار دارد.

موتور OpenVPN for Android در این پروژه کپی یا بازتوزیع نشده است؛ کاربر آن را جداگانه نصب می‌کند و این برنامه از API رسمی برای ارسال کانفیگ و کنترل تونل استفاده می‌کند.

منبع توضیح مجوز: https://github.com/schwabe/ics-openvpn/blob/master/doc/README.txt
