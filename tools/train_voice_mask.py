# Simulated power mixtures per band. Train on independent synthetic signals, no recordings.
import numpy as np
from sklearn.neural_network import MLPRegressor
rng=np.random.default_rng(278)
n=32000
def jitter(s):return np.exp(rng.normal(0,s,n))
noise=10**rng.uniform(-2,2,n)
speech=noise*10**rng.uniform(-3,2,n)
tail=noise*10**rng.uniform(-2,1.5,n)
mix=noise+speech+tail
x=np.array([np.clip(np.log(mix/(noise*jitter(.5))),-3,6),np.clip(np.log(mix/(tail*jitter(.6))),-3,6),np.clip(speech/mix+rng.normal(0,.28,n),0,1)]).T
y=np.sqrt(speech/mix)
m=MLPRegressor(hidden_layer_sizes=(8,),activation='tanh',max_iter=150,random_state=279,tol=1e-6).fit(x[:28000],y[:28000])
print(np.mean(abs(m.predict(x[28000:])-y[28000:])))
def arr(a):return '{'+','.join(f'{i:.9f}' for i in a)+'}'
open('weights','w').write('    private static final double[] W='+arr(np.c_[m.coefs_[0].T,m.intercepts_[0],m.coefs_[1]].flatten())+';\n    private static final double B='+str(float(m.intercepts_[1][0]))+';')
