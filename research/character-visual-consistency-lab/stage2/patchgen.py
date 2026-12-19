from pathlib import Path
import difflib
root='engawa/app/src/main/java/dev/muse/plus/'
with open('renderer.patch','w') as out:
 for file in ('WebpMascot.java','MascotTrack.java'):
  p=root+file
  old=Path('../../../'+p).read_text()
  s=old
  def replace(start,end,repl):
   global s
   a=s.index(start);b=s.index(end,a)
   s=s[:a]+repl+s[b:]
  if file.startswith('Webp'):
   s=s.replace('walking, blink, breathing','walking, breathing').replace('        this.blink = blink;\n','')
   replace('    private static final Set<String> GAZE','    WebpMascot(AssetManager','')
   s=s.replace(', "layers/blink_overlay"','')
   replace('        boolean canBlink =','        int saved = c.save();','''        // No compatible local lid mask in this pack. Preserve the selected face.
''')
   replace('        // Phase 8: short cross-fade','        if (drewBase) {','''        // A previous full bitmap under a translucent replacement leaves a ghost.
        // render returns false before drawing when decoding is pending.
        boolean drewBase = render(c, key);
''')
   replace('        if (overlayBlink && drewBase)','        if (sample != null)', '')
   replace('        if (GAZE.contains(key)','        c.restoreToCount(saved);','''        // The legacy eyes_normal strip contains fringe and an existing iris.
        // Never overpaint it with a second pair of pupils.
''')
  else:
   s=s.replace('if(speaking)return out("expressions/"+(mouth.isEmpty()?face:mouth),"",now,1,now);','''// Speech input cannot own the full body bitmap. Keep the ordinary pose path.
        if ("talk_large".equals(face) || "talk_small".equals(face)) face = "idle";''')
  out.writelines(difflib.unified_diff(old.splitlines(True),s.splitlines(True),'a/'+p,'b/'+p))
