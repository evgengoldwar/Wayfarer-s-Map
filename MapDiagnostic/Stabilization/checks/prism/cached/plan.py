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
lines.extend(['z-entry launch 3200','z-base move 7000 -120.5 214 -216.5 113','z-nether dim 8500 -1','z-flat open 5500 0','z-shot shot 700','z-close close 1000','z-world dim 5500 0','z-dense move 18500 -360.5 278 280.5 179','z-interop refs 1100','z-show open 16500 1','z-check check 950','z-ready open 8200 1','z-second check 850','z-observe refs 900','z-aeshot shot 700','z-hide close 1800','z-leave leave 5000','z-gc gc 3100','z-repeat gc 3200','z-end refs 1200','end quit 0'])
(p/'plan.txt').write_text('\n'.join(lines)+'\n')
