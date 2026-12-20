package com.ashi.sky.parhelion;

import android.app.Application;

/** 保存进程级 Application 引用，供后台线程/无界面输入法复用。 */
public class ParhelionApp extends Application {
    private static volatile ParhelionApp instance;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    static ParhelionApp get() {
        return instance;
    }
}
