# Why it works this way

Short answers to the questions Tozen Home and Tozen Phone raise most.

**Why no internet access?**
A launcher sees your apps, your calendar and your notifications. A phone app sees your contacts and every call. Neither needs the internet to do its job, so neither has it. It's a promise you can check in the code: there is no `INTERNET` permission.

**Then where does the weather come from?**
From [Breezy Weather](https://github.com/breezy-weather/breezy-weather), a free app that already downloads it. Tozen Home reads what Breezy has on the phone. Without Breezy, there's simply no weather line.

**Why words instead of icons?**
Icons are designed to catch your eye. Words let you find what you want and move on. Minimal phones have shown that a list of text is enough.

**Why Shizuku?**
Android doesn't let ordinary apps switch Wi-Fi, mobile data or Bluetooth. [Shizuku](https://github.com/RikkaApps/Shizuku) gives Tozen Home that ability, locally, without root. It must be restarted after each reboot (that's how Shizuku works without root). Without it, the panel opens Android's own controls.

**Why does the filter send unknown callers to voicemail instead of blocking them?**
Because the call you didn't expect is sometimes the one that matters: a doctor, a delivery, a job. Screened callers can leave a message, every screened call is listed, and calling back takes one tap.

**Why two apps instead of one?**
Each does one job and works without the other. Together, your contacts show up in the launcher's search and open in Tozen Phone.

**Why Android 14 and later?**
To build on recent Android features instead of working around old ones. That covers most phones sold since 2023.

**Why GPL 3?**
So the code stays free: anyone can use it, change it and share it, and every version built on it stays free too. What stays mine is the identity: the names, the logos and the texts about Tozen. A changed version takes another name and credits the original.

**Why not on the Play Store?**
Not planned for now. APKs are signed and published on GitHub, with the signing fingerprint in each README.
