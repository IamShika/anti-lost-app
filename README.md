# Anti-Lost

Two Android phones watch each other and warn you when one is left behind.
The plan: see the "Anti-Lost App: Development Plan" doc.

## Install the latest build from Termux

One-time setup:

```sh
pkg install git gh
gh auth login
```

Each time you want the newest build:

```sh
gh release download --repo IamShika/anti-lost-app --pattern 'anti-lost.apk' --clobber
termux-open anti-lost.apk
```

The first time, Android asks you to allow Termux to install apps. Allow it.

Watch a build while it runs:

```sh
gh run watch --repo IamShika/anti-lost-app
```
