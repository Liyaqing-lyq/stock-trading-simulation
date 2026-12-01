package edu.cufe.auction.gui;

import edu.cufe.auction.app.WorldWebApp;

/** 历史桌面入口的兼容名称，启动统一的课程网页。 */
@Deprecated
public final class AuctionApp {

    private AuctionApp() {
    }

    /**
     * 启动本机世界工作台。
     * @param args 透传给网页入口的参数
     * @throws Exception 网页启动失败
     */
    public static void main(String[] args) throws Exception {
        WorldWebApp.main(args);
    }
}
