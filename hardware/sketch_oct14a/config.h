// config.h

// Uncomment the next line for Development, comment it out for Production
// #define ENV_DEVELOPMENT 

#ifdef ENV_DEVELOPMENT
  #define ENV_BT_NAME "honda-beat-secure-BT-dev"
#else
  #define ENV_BT_NAME "honda-beat-secure-BT"
#endif