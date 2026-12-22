using Zeze.Util;

namespace Zeze.Collections
{
    // 与服务端 LinkedMap 一致，字段的特殊编号就是业务 Bean 的 TypeId。
    public static class LinkedMap
    {
        public static long GetSpecialTypeIdFromBean(ConfBean value) => value.TypeId;

        public static ConfBean CreateBeanFromSpecialTypeId(long id) => id switch
        {
            Zege.Friend.BFriend.TYPEID => new Zege.Friend.BFriend(),
            Zege.Notify.BNotify.TYPEID => new Zege.Notify.BNotify(),
            _ => null
        };
    }
}

namespace Zeze.Arch
{
    public static class Online
    {
        public static readonly BeanFactory<ConfBean> BeanFactory = new BeanFactory<ConfBean>();
        public static long GetSpecialTypeIdFromBean(ConfBean value) => value.TypeId;
        public static ConfBean CreateBeanFromSpecialTypeId(long id) => BeanFactory.Create(id);
    }
}
