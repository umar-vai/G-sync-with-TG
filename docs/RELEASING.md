# নতুন ভার্সন প্রকাশ করা

## একবারের সেটআপ (শুধু রক্ষণাবেক্ষণকারীর কম্পিউটারে)

এই দুটো জিনিস **কখনো GitHub-এ যাবে না** (`.gitignore`-এ আছে):

| ফাইল | কী আছে |
|---|---|
| `secrets.properties` | Telegram API ID/Hash, সাইনিং পাসওয়ার্ড |
| `keystore/gallerysync.jks` | অ্যাপ সাইন করার key |

> ⚠️ **keystore-টার ব্যাকআপ রাখুন** (যেমন পাসওয়ার্ড ম্যানেজার, বা অফলাইন USB-তে)। এটা হারালে আর কোনো আপডেট দেওয়া যাবে না। ইউজারদের অ্যাপ মুছে নতুন করে ইনস্টল করতে হবে, কারণ Android শুধু একই key-তে সাইন করা আপডেট নেয়। Play Store-এ তোলার সময়ও এই key লাগবে।

নতুন কম্পিউটারে: `secrets.properties.example` কপি করে `secrets.properties` বানান, আর keystore-টা `keystore/`-এ রাখুন।

## প্রতিটা রিলিজ

1. `app/build.gradle.kts`-এ `versionCode` ১ বাড়ান, আর `versionName` বাড়ান (যেমন `2.3` → `2.4`)। অ্যাপ `versionName` মিলিয়ে বোঝে নতুন ভার্সন এসেছে কিনা।
2. কোড commit করে push করুন।
3. চালান (Git Bash-এ):
   ```bash
   JAVA_HOME="C:/Program Files/Android/Android Studio/jbr" scripts/release.sh "এই ভার্সনে কী নতুন"
   ```
   স্ক্রিপ্টটা বিল্ড করে, `v2.4` ট্যাগ দেয়, আর GitHub Release বানায়। Release-এ থাকে `GallerySync.apk` আর `version.json`। অ্যাপ `version.json` পড়ে বোঝে নতুন ভার্সন আছে কিনা। এটা GitHub API দিয়ে না পড়ে সরাসরি ডাউনলোড লিংক দিয়ে পড়া হয়, তাই API-র ঘণ্টায় ৬০ বারের সীমায় আটকায় না। এই দুটো ফাইলের নাম বদলাবেন না।
4. ইনস্টল করা অ্যাপগুলো ১২ ঘণ্টার মধ্যে (Wi-Fi-তে) আপডেট পেয়ে যাবে।

## Play Store বিল্ড

```bash
./gradlew bundleRelease -PselfUpdate=false
```
এতে GitHub থেকে নিজে আপডেট হওয়ার অংশ বন্ধ থাকে। Play-তে তোলার আগে manifest থেকে `REQUEST_INSTALL_PACKAGES` আর `UPDATE_PACKAGES_WITHOUT_USER_ACTION` বাদ দিতে হবে (একটা আলাদা `play` flavor বানানো সবচেয়ে সহজ)। `QUERY_ALL_PACKAGES`, `PACKAGE_USAGE_STATS` আর `GET_ACCOUNTS`-এর জন্যও Play-তে আলাদা ব্যাখ্যা দিতে হবে।

## CI

প্রতিটা push-এ `.github/workflows/build.yml` একটা debug বিল্ড চালিয়ে দেখে কোড ঠিকমতো compile হয় কিনা। সাইন করা রিলিজ বানানো হয় শুধু নিজের কম্পিউটারে, কারণ সাইনিং key GitHub-এ রাখা হয় না।
