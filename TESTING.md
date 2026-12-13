# What has been tested

Tozen Home is used every day on a Pixel 8 (Android 16) and checked on emulators (Android 14 small screen, Android 16 large screen), with and without Shizuku, Breezy Weather and Shazam.

A few things depend on other apps or on your phone, so they can't all be tried from one device. They're listed below, each with the documentation the code follows. No code was copied from other projects. If something doesn't work on your phone, please tell us in an [issue](../../issues).

## Depends on your apps

**Search by function**
Typing "photo", "mail", "alarm" or "files" also finds the apps that do it, whatever their name. Checked on an emulator and on a Pixel 8. Tozen Home doesn't keep a list of app names: it asks Android which apps handle a photo, an email address or an alarm, and reads the category their developer declared. An app that declares nothing won't show up this way, but it's still found by its name. Sources: [Intent categories (CATEGORY_APP_...)](https://developer.android.com/reference/android/content/Intent#CATEGORY_APP_GALLERY), [ApplicationInfo.category](https://developer.android.com/reference/android/content/pm/ApplicationInfo#category).

**Banking**
Typing "bank" (or "banque", "bankieren"...) lists your banking and payment apps. Android has no way for an app to say it's a bank, so this one is the exception: Tozen Home recognises banks by name. Generic words ("bank", "banque", "banca", "banco", "sparkasse"...) catch most banks anywhere, and a short list covers banks in Belgium and France plus common neobanks and payment apps (Revolut, N26, Wise, PayPal, Klarna, Payconiq, Google Wallet, Samsung Wallet...). A bank elsewhere with none of these words in its name won't show up: please tell us in an issue and we'll add it.

**Weather**
Read from Breezy Weather's local data, which isn't officially documented. If an update of Breezy changes it, the weather line disappears until Tozen Home is updated. Nothing crashes.

## Screens

Designed for screens 360 to 430 dp wide. Tablets, landscape and foldables are not supported. Other phones may show layout glitches: please report them.

## Translations

German, Spanish, Dutch, Italian and Japanese are machine translations, checked with DeepL but not yet reviewed by native speakers. Corrections are welcome.
