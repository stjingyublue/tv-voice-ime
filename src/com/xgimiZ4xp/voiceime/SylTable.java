package com.xgimiZ4xp.voiceime;

import java.util.HashSet;

/**
 * 拼音音节表（419 个合法音节），只用于候选上屏后从拼音串里按音节扣掉已消耗的字母。
 */
public class SylTable {
    static final String RAW =
            "a,e,m,n,o,ai,an,ao,ba,bi,bo,bu,ca,ce,ci,cu,da,de,di,du,ei,en,er,fa,fo,fu,ga,ge,gu,ha,he,hm,hu,ji,ju,"
            + "ka,ke,ku,la,le,li,lo,lu,lv,ma,me,mi,mo,mu,na,ne,ng,ni,nu,nv,ou,pa,pi,po,pu,qi,qu,re,ri,ru,sa,se,si,s"
            + "u,ta,te,ti,tu,wa,wo,wu,xi,xu,ya,ye,yi,yo,yu,za,ze,zi,zu,ang,bai,ban,bao,bei,ben,bie,bin,cai,can,cao,"
            + "cen,cha,che,chi,chu,cou,cui,cun,cuo,dai,dan,dao,dei,den,dia,die,diu,dou,dui,dun,duo,eng,fan,fei,fen,"
            + "fou,gai,gan,gao,gei,gen,gou,gua,gui,gun,guo,hai,han,hao,hei,hen,hng,hou,hua,hui,hun,huo,jia,jie,jin,"
            + "jiu,jue,jun,kai,kan,kao,kei,ken,kou,kua,kui,kun,kuo,lai,lan,lao,lei,lia,lie,lin,liu,lou,lue,lun,luo,"
            + "lve,mai,man,mao,mei,men,mie,min,miu,mou,nai,nan,nao,nei,nen,nie,nin,niu,nou,nue,nun,nuo,nve,pai,pan,"
            + "pao,pei,pen,pie,pin,pou,qia,qie,qin,qiu,que,qun,ran,rao,ren,rou,rui,run,ruo,sai,san,sao,sen,sha,she,"
            + "shi,shu,sou,sui,sun,suo,tai,tan,tao,tei,tie,tou,tui,tun,tuo,wai,wan,wei,wen,xia,xie,xin,xiu,xue,xun,"
            + "yan,yao,yin,you,yue,yun,zai,zan,zao,zei,zen,zha,zhe,zhi,zhu,zou,zui,zun,zuo,bang,beng,bian,biao,bing"
            + ",cang,ceng,chai,chan,chao,chen,chou,chua,chui,chun,chuo,cong,cuan,dang,deng,dian,diao,ding,dong,duan"
            + ",fang,feng,fiao,gang,geng,gong,guai,guan,hang,heng,hong,huai,huan,jian,jiao,jing,juan,kang,keng,kong"
            + ",kuai,kuan,lang,leng,lian,liao,ling,long,luan,mang,meng,mian,miao,ming,nang,neng,nian,niao,ning,nong"
            + ",nuan,pang,peng,pian,piao,ping,qian,qiao,qing,quan,rang,reng,rong,ruan,sang,seng,shai,shan,shao,shei"
            + ",shen,shou,shua,shui,shun,shuo,song,suan,tang,teng,tian,tiao,ting,tong,tuan,wang,weng,xian,xiao,xing"
            + ",xuan,yang,ying,yong,yuan,zang,zeng,zhai,zhan,zhao,zhei,zhen,zhou,zhua,zhui,zhun,zhuo,zong,zuan,chan"
            + "g,cheng,chong,chuai,chuan,guang,huang,jiang,jiong,kuang,liang,niang,qiang,qiong,shang,sheng,shuai,sh"
            + "uan,xiang,xiong,zhang,zheng,zhong,zhuai,zhuan,chuang,shuang,zhuang";
    static HashSet<String> SET;

    public static synchronized HashSet<String> set() {
        if (SET == null) {
            HashSet<String> h = new HashSet<String>();
            String[] a = RAW.split(",");
            for (int i = 0; i < a.length; i++) if (a[i].length() > 0) h.add(a[i]);
            SET = h;
        }
        return SET;
    }

    /** 从 py 开头数 n 个音节，返回消耗掉的字母数（含隔音符） */
    public static int cutLen(String py, int n) {
        if (py == null) return 0;
        HashSet<String> h = set();
        int pos = 0;
        for (int k = 0; k < n && pos < py.length(); k++) {
            int bestLen = 0;
            int max = Math.min(6, py.length() - pos);
            for (int len = max; len >= 1; len--) {
                if (h.contains(py.substring(pos, pos + len))) { bestLen = len; break; }
            }
            if (bestLen == 0) return py.length();
            pos += bestLen;
            while (pos < py.length() && py.charAt(pos) == '\'') pos++;
        }
        return pos;
    }
}
