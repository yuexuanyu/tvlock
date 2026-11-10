import {Config} from '@remotion/cli/config';

// 复用本机 Chrome，避免下载 headless-shell（本机 raw.githubusercontent 不通）
Config.setBrowserExecutable('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');
Config.setVideoImageFormat('jpeg');
Config.setJpegQuality(96);
Config.setOverwriteOutput(true);
Config.setConcurrency(4);
