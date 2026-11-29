"""Read the exact public API of GeckoView (or any class) straight from a built Sheer APK, because CI is the only compiler and a wrong
signature costs a 10 minute round trip.  Setup once:  pip install androguard --break-system-packages
Usage:
  python3 tools/dexapi.py Sheer.apk 'Lorg/mozilla/geckoview/GeckoSession$PromptDelegate;'          # methods of that class (substring match)
  python3 tools/dexapi.py Sheer.apk 'WebExtension$Action;' --fields                                # public fields (title, badgeText...)
Download the APK from https://github.com/KillswitchYT/sheer-browser/releases/download/latest/Sheer.apk . GeckoView classes are kept by R8,
app classes are renamed. Method lines look like  name(Lparam;)Lreturn;  Java default methods are not marked, check the javadoc if unsure:
https://mozilla.github.io/geckoview/javadoc/mozilla-central/ (a few weeks ahead of the pinned engine) or the source mirror in HANDOFF section 6."""
import sys, zipfile
from loguru import logger
logger.remove()
from androguard.core.dex import DEX

if len(sys.argv) < 3:
    print(__doc__)
    sys.exit(1)
apk = zipfile.ZipFile(sys.argv[1])
fields = '--fields' in sys.argv
names = [a for a in sys.argv[2:] if not a.startswith('--')]
dexes = [DEX(apk.read(n)) for n in sorted(n for n in apk.namelist() if n.startswith('classes') and n.endswith('.dex'))]
for d in dexes:
    for c in d.get_classes():
        if any(n in c.get_name() for n in names):
            print(c.get_name(), '| super:', c.get_superclassname())
            if fields:
                for f in c.get_fields():
                    print('    F', f.get_name(), f.get_descriptor())
            else:
                for m in c.get_methods():
                    if '$' in m.get_name() and 'lambda' not in m.get_name():
                        continue
                    print('   ', m.get_name() + m.get_descriptor())
