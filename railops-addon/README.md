# RailOps Sync add-on build

Builds the RailOps Sync add-on (`java/src/jmri/jmrit/railops/`) as a JAR that installs into a
stock JMRI, without building JMRI itself.

## Build

The add-on is compiled against an installed JMRI release, so it only uses API that release has.
Point `jmri.home` (or the `JMRI_HOME` environment variable) at the oldest supported release:

```powershell
cd railops-addon
ant '-Djmri.home=C:\Program Files (x86)\JMRI'
```

The JAR is written to `build/railops-sync-<version>.jar`. The version comes from `version.*` in
`RailOps.properties`.

## Check against other JMRI releases

`ant linkcheck` builds the JAR, then checks that every class, method and field it uses from JMRI
and the libraries JMRI ships exists in `jmri.home`, and in `check.home` when that is set:

```powershell
ant linkcheck '-Djmri.home=<oldest supported JMRI>' '-Dcheck.home=<newest JMRI>'
```

`LinkCheck.java` can also be run on its own against a JMRI build folder:
`java LinkCheck.java build/railops-sync-<version>.jar ../target/classes ../lib`.

It does not see calls made through reflection, and it cannot tell whether behaviour changed, so
still try a new JMRI release by hand.

## Install

Requires JMRI 5.7.1 or later (the first release that loads plugin JARs from the settings `lib`
folder).

1. Quit JMRI.
2. Copy the JAR into the `lib` folder of the JMRI settings directory (on Windows,
   `%USERPROFILE%\JMRI\lib`). Remove any older `railops-sync-*.jar` there.
3. Start JMRI. The add-on adds **RailOps Sync** to the Tools menu, a **RailOps Sync**
   preferences pane and an **Open RailOps Sync** startup action.

The settings `lib` folder is shared by every JMRI profile of that user.
