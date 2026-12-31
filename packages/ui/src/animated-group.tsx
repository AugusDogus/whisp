"use client";

import type { Variants } from "motion/react";

import type { ReactNode } from "react";
import { Children } from "react";

import { motion } from "motion/react";

export interface AnimatedGroupProps {
  children: ReactNode;
  className?: string;
  variants: {
    container?: Variants;
    item: Variants;
  };
}

const defaultContainerVariants: Variants = {
  hidden: { opacity: 0 },
  visible: {
    opacity: 1,
    transition: {
      staggerChildren: 0.1,
    },
  },
};

function AnimatedGroup({ children, className, variants }: AnimatedGroupProps) {
  return (
    <motion.div
      initial="hidden"
      animate="visible"
      variants={variants.container ?? defaultContainerVariants}
      className={className}
    >
      {Children.map(children, (child, index) => (
        <motion.div key={index} variants={variants.item}>
          {child}
        </motion.div>
      ))}
    </motion.div>
  );
}

export { AnimatedGroup };
