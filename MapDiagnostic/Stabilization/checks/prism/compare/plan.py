from pathlib import Path
import sys
pid=sys.argv[1]
p=Path('observer/run-'+pid);p.mkdir(exist_ok=True)
lines=['menu idle 2200','baseline gc 2600']
for i in [1,2,3]:
 prefix='p'+str(i)+'-'
 for s in ['entry launch 2200'+(' '+str(i) if i>1 else ''),'move move 10000 -120.5 214 -216.5 113','flat open 3000 0','first open 12000 1','check check 750','orbit orbit 8000 1','back open 2500 1','depth check 650','off close 2000','warm open 6500 1','confirm check 750','shot shot 600','hud close 2000','save save 750','heap gc 2600','exit leave 4000','menu gc 3700']:
  lines.append(prefix+s)
lines.append('histo idle 18000')
(p/'plan.txt').write_text('\n'.join(lines)+'\n')
if len(sys.argv)<3 or sys.argv[2]!='hold':
 with (p/'plan.txt').open('a') as f:f.write('end quit 0\n')
