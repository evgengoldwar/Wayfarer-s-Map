from pathlib import Path
import sys
a=['menu idle 2200','baseline gc 2600']
for i in [1,2,3]:
 a+=[f'p{i}-'+k for k in ['entry launch 2200'+(' '+str(i) if i>1 else ''),'move move 10000','base idle 6000','heap gc 2600','exit leave 4000','menu gc 3700','repeat gc 3000','live refs 900']]
a += ['histo idle 14500','last refs 1100','x4-entry launch 3200','x4-move move 22000','x4-nogui1 idle 11000','x4-nogui2 idle 11000','x4-nogui3 idle 11000','x4-east flight 21000 -40.5 264.5','x4-east-hold idle 13500','x4-home flight 26000 -120.5 -216.5','x4-stay idle 11000','x4-exit leave 4000','x4-clean gc 3000','x4-post gc 3300','x4-live refs 1300','end quit 0']
(Path('observer/run-'+sys.argv[1])/'plan.txt').write_text('\n'.join(a)+'\n')
