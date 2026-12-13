# XferGo Internet Transfer — Firebase Setup (বাংলা)

এই সেটআপ একবারই করতে হবে। Firebase শুধু দুই ফোনের মধ্যে অস্থায়ী pairing signal আদান-প্রদানে ব্যবহৃত হবে। ভিডিও, অডিও, PDF বা অন্য ফাইল Firebase-এ আপলোড হবে না; ফাইল WebRTC DataChannel দিয়ে সরাসরি peer-to-peer পাঠানো হবে।

## ১. Firebase Project তৈরি

1. ব্রাউজারে Firebase Console খুলুন: https://console.firebase.google.com/
2. **Create a project** নির্বাচন করে নতুন project তৈরি করুন।
3. Project তৈরি হলে **Add app → Android** নির্বাচন করুন।
4. Android package name হিসেবে হুবহু লিখুন: `com.xfergo.app`
5. App registration সম্পন্ন করে `google-services.json` ফাইলটি ডাউনলোড করুন।

## ২. Anonymous Authentication চালু

1. Firebase Console-এ **Authentication** খুলুন।
2. **Sign-in method** নির্বাচন করুন।
3. **Anonymous** provider চালু করে Save করুন।

## ৩. Realtime Database তৈরি ও Rules বসানো

1. **Build → Realtime Database** খুলুন।
2. **Create Database** নির্বাচন করুন।
3. Database তৈরি হলে **Rules** tab খুলুন।
4. GitHub repository-র `firebase/database.rules.json` ফাইলের সম্পূর্ণ contents Rules editor-এ বসিয়ে Publish করুন।
5. Rules-এ `$sessionId/$pairingSecret` nested path থাকতে হবে। পুরোনো বা public read/write rules ব্যবহার করবেন না।

## ৪. GitHub Actions Secret যোগ

1. GitHub-এ `alamin999bd/XferGo` repository খুলুন।
2. **Settings → Secrets and variables → Actions** এ যান।
3. **New repository secret** চাপুন।
4. Name লিখুন: `XFERGO_FIREBASE_CONFIG_JSON`
5. Secret value-তে ডাউনলোড করা `google-services.json` ফাইলের সম্পূর্ণ text contents পেস্ট করুন।
6. Save করুন।

**সতর্কতা:** Google account password, Firebase service-account JSON, private key বা keystore এখানে দেবেন না। শুধু Android app-এর `google-services.json` ব্যবহার করবেন।

## ৫. Build ও পরীক্ষা

- Secret যোগ করার পর পরবর্তী Android CI run-এ Firebase config স্বয়ংক্রিয়ভাবে APK-তে যোগ হবে।
- Config না থাকলে Internet Transfer screen setup-required বার্তা দেখাবে; একই Wi-Fi/hotspot-এর Offline/LAN transfer আগের মতো চলবে।
- Remote transfer পরীক্ষা করতে দুইটি Android ফোন, দুইটি আলাদা network (যেমন Wi-Fi ও mobile data), এবং Firebase setup সম্পন্ন থাকা দরকার।
- প্রথম সংস্করণে STUN ব্যবহার করা হয়েছে। কিছু carrier NAT বা firewall-এ direct connection নাও হতে পারে; TURN fallback এখনো যুক্ত নয়।
- Remote connection হারালে বর্তমান সংস্করণে transfer নতুন করে শুরু করতে হবে; remote resume এখনো নেই।

## নিরাপত্তা নোট

Pairing QR-এ স্বল্পমেয়াদি one-time secret থাকে। QR কেবল নির্দিষ্ট receiver-কে দিন। Firebase rules session ID এবং secret দুটোই চায়, session তিন মিনিটে expire হয়, এবং database-এ file bytes বা filenames রাখা হয় না।
