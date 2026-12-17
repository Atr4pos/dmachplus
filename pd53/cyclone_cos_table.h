// Pd 0.56-5 and 0.57-0 retain the pre-0.55 table in d_osc.c but omit it from m_pd.h.
// Only Cyclone's sic.c needs the legacy declarations.
extern float *cos_table;
#define COSTABSIZE 512
