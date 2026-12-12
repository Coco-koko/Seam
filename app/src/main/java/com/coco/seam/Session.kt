package com.coco.seam

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 程序層級的工作狀態。畫面（Activity）會被系統重建——換桌布配色、換字型、深淺色切換都會——
 * 所以清單、設定和背景工作都放這裡，重建後的新畫面直接接手。
 */
object Session {
    val items = ArrayList<Item>()
    val opts = Options()
    var selected = -1
    val worker: ExecutorService = Executors.newSingleThreadExecutor()

    /** 目前在畫面上的那一個；背景工作做完時交給它更新畫面。 */
    var current: MainActivity? = null
}
